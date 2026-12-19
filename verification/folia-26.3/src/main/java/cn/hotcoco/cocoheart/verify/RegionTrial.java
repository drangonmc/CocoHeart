package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneLampBlock;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.block.BlockFace;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 隔离测试服专用。通过载入中间区块触发自然合并，不改地区时钟或调度器。 */
public final class RegionTrial extends JavaPlugin implements Listener {
    private static final int X = 40;
    private static final int Z = 96;
    private static final int DELAY = 220;
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger done = new AtomicInteger();
    private final AtomicInteger beforeUnload = new AtomicInteger(2);
    private final Site west = new Site(-X);
    private final Site east = new Site(X);
    private World world;
    private String phase;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        phase = System.getProperty("cocoheart.regionTrial", "");
        require(world.getName().startsWith("cocoheart_trial_")
                && List.of("live", "save", "read", "unload").contains(phase), "expected isolated world");
        Bukkit.getPluginManager().registerEvents(this, this);
        // 两端错开启动，让它们各自运行一段时间。实际时差要从队列里读出来。
        start(west, 3);
        start(east, phase.equals("read") ? 3 : 3 + Integer.getInteger("cocoheart.trialGap", 45));
    }

    private void start(Site site, int delay) {
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            world.setChunkForceLoaded(site.x, Z, true);
            Bukkit.getRegionScheduler().runDelayed(this, world, site.x, Z, ignored -> site.begin(), 8);
        }, delay);
    }

    private void connect() {
        int step = Boolean.getBoolean("cocoheart.reverse") ? -8 : 8;
        int first = step > 0 ? -X : X;
        int links = 2 * X / Math.abs(step) - 1;
        // 两个地区可能在最后几次载入之前就已合并。等两端和中间所有任务都就绪再释放。
        beforeUnload.addAndGet(links);
        for (int i = 1; i <= links; i++) {
            int x = first + step * i;
            Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
                world.setChunkForceLoaded(x, Z, true);
                if (phase.equals("unload")) {
                    releaseWhenReady();
                }
            }, i * 3L);
        }
    }

    private void releaseWhenReady() {
        if (beforeUnload.decrementAndGet() != 0) {
            return;
        }
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            for (int x = -X; x <= X; x += 8) {
                world.setChunkForceLoaded(x, Z, false);
            }
            // 等到两个区块都从管理器消失，再重新加载。只收到卸载事件还不算。
            var holders = ((CraftWorld) world).getHandle().moonrise$getChunkTaskScheduler().chunkHolderManager;
            var polls = new AtomicInteger();
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
                require(polls.incrementAndGet() <= 300, "unload not observed");
                if (holders.getChunkHolder(-X, Z) == null && holders.getChunkHolder(X, Z) == null) {
                    task.cancel();
                    getLogger().info("REGION_TRIAL_UNLOADED both");
                    for (var site : List.of(west, east)) {
                        world.setChunkForceLoaded(site.x, Z, true);
                        Bukkit.getRegionScheduler().runDelayed(this, world, site.x, Z, ignored -> site.reload(), 8);
                    }
                }
            }, 2, 2);
        });
    }

    @EventHandler
    public void onLamp(BlockRedstoneEvent event) {
        var block = event.getBlock();
        if (block.getWorld() == world && event.getNewCurrent() == 0) {
            Site site = block.getX() < 0 ? west : east;
            site.record(block, true);
        }
    }

    @EventHandler
    public void onWater(BlockFromToEvent event) {
        var block = event.getBlock();
        if (block.getWorld() == world && event.getFace() == BlockFace.DOWN) {
            Site site = block.getX() < 0 ? west : east;
            site.record(block, false);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    // 站点内可变数据只在该区块的所属地区访问。两地只共享开始与结束的计数。
    private final class Site {
        private final int x;
        private final List<Integer> lamps = new ArrayList<>();
        private final List<Integer> water = new ArrayList<>();
        private long initialDue;
        private long earlyDue;
        private long expectedDue;
        private int pulses, executions, waited;

        Site(int x) {
            this.x = x;
        }

        private BlockPos position(int index, boolean lamp) {
            return new BlockPos(x * 16 + 1 + index * 2, lamp ? 120 : 105, Z * 16 + (lamp ? 3 : 9));
        }

        private ServerLevel level() {
            require(Bukkit.isOwnedByCurrentRegion(world, x, Z), "wrong owner");
            return ((CraftWorld) world).getHandle();
        }

        private void log(String message) {
            getLogger().info("REGION_TRIAL x=" + x + " owner=" + TickRegionScheduler.getCurrentRegion().id
                    + " time=" + level().getRedstoneGameTime() + " " + message);
        }

        private void begin() {
            var level = level();
            level.getChunk(x, Z);
            if (Boolean.getBoolean("cocoheart.readyFirst")) {
                // 只改变独立对照组的起跑条件。原始冷启动仍然严格检查原来的到期时间。
                if (!level.isPositionTickingWithEntitiesLoaded(net.minecraft.world.level.ChunkPos.pack(position(7, true)))) {
                    require(++waited <= 100, "block ticking not ready x=" + x);
                    Bukkit.getRegionScheduler().runDelayed(RegionTrial.this, world, x, Z, task -> begin(), 1);
                    return;
                }
                getLogger().info("CLOCK_READY x=" + x + " waited=" + waited);
            }
            if (phase.equals("read")) {
                inspect("RELOAD");
                checkLater();
                return;
            }
            require(!Bukkit.isOwnedByCurrentRegion(world, -x, Z), "sites already connected");
            if (phase.equals("live") && java.nio.file.Files.isRegularFile(java.nio.file.Path.of("merge-clock.trial"))) {
                // 两个任务在连接两地之前排入。同一地点留一个逐刻对照，避免用现实时间判定游戏刻。
                Bukkit.getRegionScheduler().runAtFixedRate(RegionTrial.this, world, x, Z, task -> {
                    if (++pulses == 130) {
                        task.cancel();
                        require(executions == 1, "delayed task not executed exactly once");
                    }
                }, 1, 1);
                Bukkit.getRegionScheduler().runDelayed(RegionTrial.this, world, x, Z, task -> {
                    require(Bukkit.isOwnedByCurrentRegion(world, x, Z) && ++executions == 1, "task owner or count");
                    // 同刻先后由任务队列决定，允许该刻的计数任务尚未运行。
                    require(pulses == 119 || pulses == 120, "delayed task shifted at merge");
                    getLogger().info("CLOCK_DELIVERY x=" + x + " pulses=" + pulses + " merged="
                            + Bukkit.isOwnedByCurrentRegion(world, -x, Z));
                }, 120);
            }
            initialDue = level.getRedstoneGameTime() + DELAY;
            prepare(level);
            inspect("BEFORE");
            if (ready.incrementAndGet() == 2) {
                connect();
            }
            Bukkit.getRegionScheduler().runAtFixedRate(RegionTrial.this, world, x, Z, task -> {
                if (Bukkit.isOwnedByCurrentRegion(world, -x, Z)) {
                    task.cancel();
                    inspect("MERGED");
                    // 新增比原队首更早的动作，检查接手地区是否真正收到通知。
                    var pos = position(7, true);
                    level().setBlock(pos, Blocks.REDSTONE_LAMP.defaultBlockState()
                            .setValue(RedstoneLampBlock.LIT, true), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                    earlyDue = level().getRedstoneGameTime() + 5;
                    if (java.nio.file.Files.isRegularFile(java.nio.file.Path.of("merge-clock.trial"))) {
                        // T 刻也取样，区分已有地形、可推进方块和可推进实体三种状态。
                        observeEarly(pos);
                        Bukkit.getRegionScheduler().runAtFixedRate(RegionTrial.this, world, x, Z, observer -> {
                            long now = level().getRedstoneGameTime();
                            if (now > earlyDue + 3) {
                                observer.cancel();
                                return;
                            }
                            observeEarly(pos);
                        }, 1, 1);
                    }
                    level().getBlockTicks().schedule(new ScheduledTick<>(Blocks.REDSTONE_LAMP, pos,
                            earlyDue, TickPriority.NORMAL, level().nextSubTickCount()));
                    Bukkit.getRegionScheduler().runDelayed(RegionTrial.this, world, x, Z, ignored -> afterEarly(), 10);
                }
            }, 1, 1);
        }

        private void observeEarly(BlockPos pos) {
            var level = level();
            boolean ready = level.isPositionTickingWithEntitiesLoaded(net.minecraft.world.level.ChunkPos.pack(pos));
            getLogger().info("EARLY_SITE x=" + x + " time=" + level.getRedstoneGameTime() + " due=" + earlyDue
                    + " ready=" + ready + " owner=" + TickRegionScheduler.getCurrentRegion().id
                    + " entities=" + level.isPositionEntityTicking(pos));
        }

        private void prepare(ServerLevel level) {
            if (phase.equals("unload")) {
                var barrel = world.getBlockAt(x * 16 + 5, 90, Z * 16 + 5);
                barrel.setType(Material.BARREL, false);
                var inventory = ((Barrel) barrel.getState()).getInventory();
                inventory.setItem(13, new ItemStack(Material.EMERALD, x < 0 ? 19 : 23));
            }
            int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
            for (int index = 0; index < 7; index++) {
                // 低优先级先加入，正确的执行顺序应当恰好相反。
                var priority = TickPriority.values()[6 - index];
                BlockPos lamp = position(index, true);
                level.setBlock(lamp, Blocks.REDSTONE_LAMP.defaultBlockState()
                        .setValue(RedstoneLampBlock.LIT, true), flags);
                level.getBlockTicks().schedule(new ScheduledTick<>(Blocks.REDSTONE_LAMP, lamp,
                        initialDue, priority, level.nextSubTickCount()));

                BlockPos source = position(index, false);
                // 每个水源只能向下流一格，避免邻近水源相互影响。
                for (int dy = 0; dy >= -1; dy--) {
                    var p = source.offset(0, dy, 0);
                    for (var side : List.of(p.north(), p.south(), p.east(), p.west())) {
                        level.setBlock(side, Blocks.STONE.defaultBlockState(), flags);
                    }
                }
                level.setBlock(source.below(2), Blocks.STONE.defaultBlockState(), flags);
                level.setBlock(source, Blocks.WATER.defaultBlockState(), flags);
                // 放水自带一次普通更新。仅在布置样本时替换这一个位置的动作。
                fluidQueue().removeIf(tick -> tick.pos().equals(source));
                level.getFluidTicks().schedule(new ScheduledTick<>(Fluids.WATER, source,
                        initialDue, priority, level.nextSubTickCount()));
            }
        }

        private LevelChunkTicks<Fluid> fluidQueue() {
            return (LevelChunkTicks<Fluid>) level().getChunk(x, Z).getFluidTicks();
        }

        private void inspect(String stage) {
            var blocks = (LevelChunkTicks<Block>) level().getChunk(x, Z).getBlockTicks();
            var fluids = fluidQueue();
            var blockTicks = blocks.getAll().filter(t -> t.type() == Blocks.REDSTONE_LAMP).toList();
            var fluidTicks = fluids.getAll().filter(t -> t.type() == Fluids.WATER).toList();
            require(blockTicks.size() == 7 && fluidTicks.size() == 7, "missing or extra entries");
            expectedDue = blockTicks.getFirst().triggerTick();
            require(expectedDue - level().getRedstoneGameTime() > 0, "ticks already due");
            log(stage + " due=" + expectedDue + " lamps=" + priorities(blockTicks, true)
                    + " water=" + priorities(fluidTicks, false));
        }

        private String priorities(List<? extends ScheduledTick<?>> ticks, boolean lamp) {
            StringBuilder result = new StringBuilder();
            for (int index = 0; index < 7; index++) {
                BlockPos pos = position(index, lamp);
                var entry = ticks.stream().filter(t -> t.pos().equals(pos)).findFirst().orElseThrow();
                require(entry.triggerTick() == expectedDue, "inconsistent deadlines");
                result.append(entry.priority().ordinal());
            }
            return result.toString();
        }

        private void record(org.bukkit.block.Block block, boolean lamp) {
            int index = ((block.getX() & 15) - 1) / 2;
            var pos = position(index, lamp);
            if (block.getX() != pos.getX() || block.getY() != pos.getY() || block.getZ() != pos.getZ()) {
                return;
            }
            long due = lamp && index == 7 ? earlyDue : expectedDue;
            long actual = level().getRedstoneGameTime();
            if (lamp && index == 7) {
                getLogger().info("LAMP_EVENT x=" + x + " due=" + due + " actual=" + actual
                        + " ready=" + level().isPositionTickingWithEntitiesLoaded(net.minecraft.world.level.ChunkPos.pack(pos))
                        + " entities=" + level().isPositionEntityTicking(pos));
            }
            require(actual == due, "wrong execution time x=" + x + " index=" + index
                    + " expected=" + due + " actual=" + actual + " owner=" + TickRegionScheduler.getCurrentRegion().id);
            (lamp ? lamps : water).add(index);
        }

        private void afterEarly() {
            require(lamps.equals(List.of(7)) && water.isEmpty(), "new earliest tick not delivered once x=" + x + " due=" + earlyDue
                    + " actual=" + level().getRedstoneGameTime() + " lamps=" + lamps);
            lamps.clear();
            inspect("EARLY_OK");
            if (phase.equals("save")) {
                finish();
            } else if (phase.equals("unload")) {
                releaseWhenReady();
            } else {
                checkLater();
            }
        }

        private void reload() {
            level().getChunk(x, Z);
            var barrel = (Barrel) world.getBlockAt(x * 16 + 5, 90, Z * 16 + 5).getState();
            var inventory = barrel.getInventory();
            var item = inventory.getItem(13);
            require(item != null && item.getType() == Material.EMERALD
                    && item.getAmount() == (x < 0 ? 19 : 23), "barrel contents changed");
            for (int slot = 0; slot < inventory.getSize(); slot++) {
                require(slot == 13 || inventory.getItem(slot) == null, "unexpected extra item");
            }
            inspect("RELOAD");
            checkLater();
        }

        private void checkLater() {
            long delay = expectedDue - level().getRedstoneGameTime() + 10;
            Bukkit.getRegionScheduler().runDelayed(RegionTrial.this, world, x, Z, task -> {
                for (int i = 0; i < 7; i++) {
                    require(!level().getBlockState(position(i, true)).getValue(RedstoneLampBlock.LIT), "lamp still lit");
                    require(level().getFluidState(position(i, false).below()).is(Fluids.FLOWING_WATER), "water missing");
                }
                log("RESULT lamps=" + lamps + " water=" + water);
                finish();
            }, delay);
        }

        private void finish() {
            if (done.incrementAndGet() == 2) {
                getLogger().info("REGION_TRIAL_DONE " + phase + " " + world.getUID());
            }
        }
    }
}
