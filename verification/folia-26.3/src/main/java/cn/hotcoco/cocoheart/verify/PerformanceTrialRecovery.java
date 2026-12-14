package cn.hotcoco.cocoheart.verify;

import static cn.hotcoco.cocoheart.verify.PerformanceTrial.LANES;
import static cn.hotcoco.cocoheart.verify.PerformanceTrial.require;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.io.IOException;
import java.io.UncheckedIOException;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.HopperBlockEntity;

/** 单独的恢复场。先核实两侧文件的实际内容，再允许控制器发出中断。 */
final class PerformanceTrialRecovery {
    private static final int FULL = 16;

    private PerformanceTrialRecovery() {}

    static void run(PerformanceTrial plugin, ServerLevel level, String phase) {
        switch (phase) {
            case "recover-seed" -> {
                var rows = PerformanceTrial.warehouse(level, 24, 96, LANES, true, true);
                PerformanceTrial.check(rows, 0);
            }
            case "recover-read", "recover-repeat" -> advance(level, FULL, FULL);
            case "recover-auto" -> {
                new Automatic(plugin, level).start();
                return;
            }
            case "recover-source", "recover-target" -> {
                advance(level, 0, FULL);
                int saved = phase.equals("recover-source") ? 24 : 25;
                level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(saved, 96).save(false);
                MoonriseRegionFileIO.flush(level);
                require(matchesFile(level, 24, saved == 24 ? FULL : 0)
                        && matchesFile(level, 25, saved == 25 ? FULL : 0), "expected one changed file");
                plugin.getLogger().info("PERF_DISK oneSide=" + saved + " lanes=96 moves=816");
            }
            default -> throw new IllegalArgumentException(phase);
        }
        plugin.getLogger().info("PERF_RECOVERY " + phase + " lanes=96");
    }

    private static BlockPos position(int index) {
        return new BlockPos(399, 70 + (index / 16) * 3, 1536 + index % 16);
    }

    private static int amount(int index, int step) {
        return Math.min(step, index % 16 + 1);
    }

    private static void advance(ServerLevel level, int before, int after) {
        int total = 0;
        for (int index = 0; index < LANES; index++) {
            var pos = position(index);
            var hopper = (HopperBlockEntity) level.getBlockEntity(pos);
            var target = (Container) level.getBlockEntity(pos.east());
            int count = amount(index, after);
            for (int i = amount(index, before); i < count; i++) {
                hopper.setCooldown(0);
                HopperBlockEntity.pushItemsTick(level, pos, hopper.getBlockState(), hopper);
                hopper.setCooldown(1_000_000);
            }
            total += count;
            PerformanceTrial.check(new PerformanceTrial.Lane[]{new PerformanceTrial.Lane(hopper, target)}, count);
        }
        if (after == FULL) require(total == 816, "unexpected total");
    }

    private static boolean matchesFile(ServerLevel level, int x, int step) {
        var file = MoonriseRegionFileIO.getControllerFor(level, MoonriseRegionFileIO.RegionFileType.CHUNK_DATA);
        try {
            var chunk = file.getCache().read(new ChunkPos(x, 96));
            require(chunk != null, "missing file");
            boolean[] found = new boolean[LANES];
            boolean matches = true;
            for (var tag : chunk.getListOrEmpty("block_entities")) {
                var data = (CompoundTag) tag;
                int y = data.getInt("y").orElseThrow();
                int z = data.getInt("z").orElseThrow();
                int i = ((y - 70) / 3) * 16 + z - 1536;
                require(i >= 0 && i < LANES && !found[i], "duplicate lane");
                var pos = position(i);
                require(pos.getX() + x - 24 == data.getInt("x").orElseThrow()
                        && y == pos.getY() && z == pos.getZ(), "wrong position");
                found[i] = true;
                int count = 0;
                for (var slot : data.getListOrEmpty("Items")) {
                    var item = (CompoundTag) slot;
                    if (item.getIntOr("Slot", 0) == 0) {
                        require(count == 0 && item.getStringOr("id", "").equals("minecraft:diamond"), "wrong disk item");
                        count = item.getIntOr("count", 1);
                        require(count > 0, "invalid count");
                    }
                }
                int moved = amount(i, step);
                matches &= count == (x == 24 ? 64 - moved : moved);
            }
            for (boolean present : found) require(present, "missing lane");
            return matches;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** 不手动保存。等到自动检查后直接读取区块文件，时间包含最多几刻的轮询延迟。 */
    private static final class Automatic {
        private final PerformanceTrial plugin;
        private final ServerLevel level;
        private int step;
        private int elapsed;
        private long previous;
        private long lastScan;
        private long detected;
        private long gap;

        Automatic(PerformanceTrial plugin, ServerLevel level) {
            this.plugin = plugin;
            this.level = level;
        }

        private long scan() {
            return level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(24, 96).lastAutoSave;
        }

        void start() {
            require(level.paperConfig().chunks.autoSaveInterval.value() == 80, "wrong autosave interval");
            next();
            org.bukkit.Bukkit.getRegionScheduler().runAtFixedRate(plugin, level.getWorld(), 24, 96, task -> {
                long now = System.nanoTime();
                require(++elapsed <= 200, "autosave timeout");
                if (detected == 0 && scan() != lastScan) {
                    detected = now;
                    gap = now - previous;
                }
                previous = now;
                if (detected == 0 || elapsed % 2 != 0) return;
                if (!matchesFile(level, 24, step) || !matchesFile(level, 25, step)) return;
                plugin.getLogger().info("PERF_AUTO step=" + step + " elapsed=" + elapsed
                        + " scanGapNs=" + gap + " observedAfterNs=" + (System.nanoTime() - detected));
                if (step == FULL) {
                    task.cancel();
                    plugin.getLogger().info("PERF_RECOVERY recover-auto lanes=96");
                } else {
                    next();
                }
            }, 1, 1);
        }

        private void next() {
            lastScan = scan();
            detected = 0;
            elapsed = 0;
            advance(level, step, step + 4);
            step += 4;
            previous = System.nanoTime();
        }
    }
}
