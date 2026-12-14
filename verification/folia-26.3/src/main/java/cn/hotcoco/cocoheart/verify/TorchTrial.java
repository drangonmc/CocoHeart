package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneTorchBlock;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 用实际方块驱动火把。不给火把添加记录，不改变地区时钟。 */
public final class TorchTrial extends JavaPlugin {
    private static final int Z = 96;
    private final List<Site> sites = List.of(new Site(-40), new Site(40));
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger done = new AtomicInteger();
    private World world;
    private ServerLevel level;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_torch"));
        level = ((CraftWorld) world).getHandle();
        for (var site : sites) {
            Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
                world.setChunkForceLoaded(site.x, Z, true);
                Bukkit.getRegionScheduler().runDelayed(this, world, site.x, Z, ignored -> {
                    level.getChunk(site.x, Z);
                    if (ready.incrementAndGet() == 2) {
                        sites.forEach(Site::begin);
                    }
                }, 8);
            }, site.x < 0 ? 3 : 48);
        }
    }

    private void connect() {
        int direction = Boolean.getBoolean("cocoheart.reverse") ? -1 : 1;
        for (int step = 1; step <= 9; step++) {
            int x = direction * (step * 8 - 40);
            Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> world.setChunkForceLoaded(x, Z, true), step * 2L);
        }
    }

    private static void require(boolean value) {
        if (!value) {
            throw new IllegalStateException("torch fixture incomplete");
        }
    }

    private final class Site {
        private final int x;
        private final BlockPos test;
        private final BlockPos recent;
        private final BlockPos fast;
        private int step;
        private long initialRegion;
        private long start;
        private long mergedRegion;
        private boolean lit;

        Site(int x) {
            this.x = x;
            this.test = new BlockPos(x * 16 + 3, 75, Z * 16 + 4);
            this.recent = test.offset(4, 0, 0);
            this.fast = test.offset(8, 0, 0);
        }

        void begin() {
            Bukkit.getRegionScheduler().runAtFixedRate(TorchTrial.this, world, x, Z, task -> {
                tick();
                if (step++ == 215) {
                    task.cancel();
                }
            }, 1, 1);
        }

        private void power(BlockPos pos, boolean powered) {
            level.setBlockAndUpdate(pos.below(), (powered ? Blocks.REDSTONE_BLOCK : Blocks.STONE).defaultBlockState());
        }

        private boolean on(BlockPos pos) {
            return level.getBlockState(pos).getValue(RedstoneTorchBlock.LIT);
        }

        private void tick() {
            long now = level.getRedstoneGameTime();
            if (step == 0) {
                initialRegion = TickRegionScheduler.getCurrentRegion().id;
                start = now;
                for (var pos : List.of(test, recent, fast)) {
                    power(pos, false);
                    level.setBlockAndUpdate(pos, Blocks.REDSTONE_TORCH.defaultBlockState());
                }
            }
            if (step <= 45 && step % 3 == 0) {
                if (step <= 39) {
                    power(test, step % 6 == 0);
                }
                power(fast, step % 6 == 0);
            }
            if (step == 48 || step == 51) {
                power(recent, step == 48);
            }
            if (step == 54) {
                require(!on(fast) && on(test) && on(recent));
                var history = level.getCurrentWorldData().redstoneUpdateInfos;
                for (var pos : List.of(test, fast, recent)) {
                    long count = history.stream().filter(toggle -> toggle.pos.equals(pos)).count();
                    require(count == (pos == test ? 7 : pos == fast ? 8 : 1));
                }
                getLogger().info("WORLD_TRIAL x=" + x + " region=" + initialRegion + " start=" + start + " pulses=7/8/1");
                if (ready.incrementAndGet() == 4) {
                    connect();
                }
            }
            if (step == 84) {
                require(Bukkit.isOwnedByCurrentRegion(world, -x, Z));
                mergedRegion = TickRegionScheduler.getCurrentRegion().id;
                power(test, true);
            }
            if (step == 87) {
                require(!on(test));
                power(test, false);
            }
            if (step == 94) {
                require(!on(fast) && on(recent));
                lit = on(test);
                getLogger().info("WORLD_TRIAL x=" + x + " merged=" + mergedRegion + " time=" + now
                        + " spacedLit=" + lit + " rapidLit=false");
            }
            if (step == 215) {
                require(on(fast));
                if (done.incrementAndGet() == 2) {
                    var a = sites.getFirst();
                    var b = sites.getLast();
                    require(a.initialRegion != b.initialRegion && a.start != b.start && a.mergedRegion == b.mergedRegion);
                    getLogger().info("WORLD_TRIAL_DONE torch " + (a.lit && b.lit ? "PASS" : "FAIL") + " rapidRecovered=2");
                }
            }
        }
    }
}
