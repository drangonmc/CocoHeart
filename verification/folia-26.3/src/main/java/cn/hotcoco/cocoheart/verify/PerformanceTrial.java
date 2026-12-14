package cn.hotcoco.cocoheart.verify;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 只在新测试世界运行。固定次数的定向搬运与正常世界运行分开计量。 */
public final class PerformanceTrial extends JavaPlugin {
    static final int LANES = 96;
    private static final int WARMUP = 16;
    private static final int ROUNDS = 64;
    private static final int PAUSE = 1_000_000;
    private final ThreadMXBean threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_performance"),
                "isolated performance trial only");
        String phase = System.getProperty("cocoheart.regionTrial", "");
        if (phase.startsWith("regions-")) {
            int cycles = Integer.parseInt(phase.substring("regions-".length()));
            require(cycles >= 1, "missing cycles");
            Bukkit.getPluginManager().registerEvents(new PerformanceTrialRegions(this, world, cycles), this);
            return;
        }
        require(phase.equals("warehouse") || phase.equals("local") || phase.startsWith("recover-"), "unknown scenario");
        require(threads != null && threads.isThreadAllocatedMemoryEnabled() && threads.isThreadCpuTimeEnabled(),
                "requires thread CPU and allocation counters");
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            world.setChunkForceLoaded(24, 96, true);
            world.setChunkForceLoaded(25, 96, true);
            Bukkit.getRegionScheduler().runDelayed(this, world, 24, 96, ignored -> {
                ServerLevel level = ((CraftWorld) world).getHandle();
                if (phase.startsWith("recover-")) {
                    PerformanceTrialRecovery.run(this, level, phase);
                    return;
                }
                var local = new Batch("local", warehouse(level, 24, 96, LANES, false, true));
                if (phase.equals("local")) {
                    localOnly(level, local);
                    return;
                }
                var cross = new Batch("cross", warehouse(level, 24, 96, LANES, true, true));
                measure(level, local, cross);
            }, 30);
        }, 5);
    }

    // 只走同区块，先单独热身三整轮，排除同场跨区块工作对编译和内存回收的影响。
    private int round;

    private void localOnly(ServerLevel level, Batch local) {
        Bukkit.getRegionScheduler().runAtFixedRate(this, level.getWorld(), 24, 96, task -> {
            if (round > 0 && round % ROUNDS == 0) {
                check(local.rows, ROUNDS);
                if (round == 4 * ROUNDS) {
                    task.cancel();
                    local.report();
                    getLogger().info("PERF_DONE local lanes=" + LANES + " moves=" + round * LANES);
                    return;
                }
                for (var lane : local.rows) {
                    lane.barrel.setItem(0, ItemStack.EMPTY);
                    lane.hopper.setItem(0, new ItemStack(Items.DIAMOND, 64));
                }
            }
            local.move(level, round++ % ROUNDS);
        }, 5, 1);
    }

    private void measure(ServerLevel level, Batch local, Batch cross) {
        Bukkit.getRegionScheduler().runAtFixedRate(this, level.getWorld(), 24, 96, task -> {
            int i = round++;
            if (i % 2 == 0) {
                local.move(level, i);
                cross.move(level, i);
            } else {
                cross.move(level, i);
                local.move(level, i);
            }
            if (i + 1 == ROUNDS) {
                task.cancel();
                for (var batch : List.of(local, cross)) {
                    check(batch.rows, ROUNDS);
                    batch.report();
                }
                getLogger().info("PERF_DONE warehouse lanes=" + LANES + " moves=" + ROUNDS * LANES * 2);
            }
        }, 5, 1);
    }

    private final class Batch {
        private final String name;
        private final Lane[] rows;
        private final long[] elapsed = new long[ROUNDS - WARMUP];
        private final long[] allocated = new long[ROUNDS - WARMUP];
        private final long[] cpu = new long[ROUNDS - WARMUP];

        Batch(String name, Lane[] rows) {
            this.name = name;
            this.rows = rows;
        }

        void move(ServerLevel level, int round) {
            // 世界照常运转，样本漏斗在两批之间暂停。只在本地线程调用真实的漏斗搬运。
            long bytes = threads.getCurrentThreadAllocatedBytes();
            long work = threads.getCurrentThreadCpuTime();
            long start = System.nanoTime();
            for (var row : rows) {
                var hopper = row.hopper;
                hopper.setCooldown(0);
                HopperBlockEntity.pushItemsTick(level, hopper.getBlockPos(), hopper.getBlockState(), hopper);
                hopper.setCooldown(PAUSE);
            }
            int index = round - WARMUP;
            if (index >= 0) {
                elapsed[index] = System.nanoTime() - start;
                cpu[index] = threads.getCurrentThreadCpuTime() - work;
                allocated[index] = threads.getCurrentThreadAllocatedBytes() - bytes;
            }
        }

        void report() {
            getLogger().info("PERF_BATCH " + name + " ns=" + Arrays.toString(elapsed));
            getLogger().info("PERF_BATCH " + name + " bytes=" + Arrays.toString(allocated));
            getLogger().info("PERF_BATCH " + name + " cpu=" + Arrays.toString(cpu));
        }
    }

    record Lane(HopperBlockEntity hopper, Container barrel) {}

    static Lane[] warehouse(ServerLevel level, int x, int z, int count, boolean cross, boolean paused) {
        require(Bukkit.isOwnedByCurrentRegion(level.getWorld(), x, z)
                && Bukkit.isOwnedByCurrentRegion(level.getWorld(), x + 1, z), "wrong region");
        Lane[] lanes = new Lane[count];
        for (int i = 0; i < count; i++) {
            var pos = new BlockPos(x * 16 + (cross ? 15 : 9), 70 + (i / 16) * 3, z * 16 + i % 16);
            level.setBlock(pos.east(), Blocks.BARREL.defaultBlockState(), 2);
            level.setBlock(pos, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.EAST), 2);
            var hopper = (HopperBlockEntity) level.getBlockEntity(pos);
            var barrel = (Container) level.getBlockEntity(pos.east());
            require(hopper.isEmpty() && barrel.isEmpty(), "expected unused lane");
            hopper.setItem(0, new ItemStack(Items.DIAMOND, 64));
            for (int slot = 1; slot <= 8; slot++) barrel.setItem(slot, new ItemStack(Items.DIRT, slot));
            hopper.setCooldown(paused ? PAUSE : 0);
            lanes[i] = new Lane(hopper, barrel);
        }
        return lanes;
    }

    static void check(Lane[] lanes, int moved) {
        for (var row : lanes) {
            verify(row.hopper, 0, 64 - moved);
            verify(row.barrel, 0, moved);
            for (int slot = 1; slot < row.hopper.getContainerSize(); slot++) {
                require(row.hopper.getItem(slot).isEmpty(), "unexpected hopper contents");
            }
            for (int slot = 1; slot < row.barrel.getContainerSize(); slot++) {
                var item = row.barrel.getItem(slot);
                require(slot <= 8 ? item.is(Items.DIRT) && item.getCount() == slot : item.isEmpty(), "barrel changed");
            }
        }
    }

    private static void verify(Container container, int slot, int count) {
        var stack = container.getItem(slot);
        require(count == 0 ? stack.isEmpty() : stack.is(Items.DIAMOND) && stack.getCount() == count, "wrong transfer count");
    }

    static void require(boolean valid, String message) {
        if (!valid) throw new IllegalStateException(message);
    }
}
