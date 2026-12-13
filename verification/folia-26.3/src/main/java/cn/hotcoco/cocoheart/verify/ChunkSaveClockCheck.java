package cn.hotcoco.cocoheart.verify;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;

/** 复现上次保存的数字与新地区当前时间恰好相等时，卸载前的漏存。 */
public final class ChunkSaveClockCheck {
    public static void main(String[] args) {
        check(0, 0);
        check(30, 0);
        check(30, 25);
        check(30, -30);
        check(30, 17, -47);
        check(0, 25);
        check(0, -25);
        System.out.println("CHUNK_CLOCK_OK cases=7");
    }

    private static void check(long elapsed, long... offsets) {
        long now = 100;
        var queue = new LevelChunkTicks<String>();
        queue.schedule(new ScheduledTick<>("lamp", BlockPos.ZERO, now + 50, TickPriority.HIGH, 1));
        var onDisk = queue.pack(now);
        queue.moonrise$clearDirty();
        now += elapsed;
        for (long offset : offsets) {
            queue.offsetTicks(offset);
            now += offset;
        }

        // 与 LevelChunk.isUnsaved 一样，其他数据没变时由待执行队列决定是否要存盘。
        boolean save = queue.moonrise$isDirty(now);
        if (save) {
            onDisk = queue.pack(now);
        }
        var read = new LevelChunkTicks<>(List.copyOf(onDisk));
        read.unpack(900);
        var action = read.poll();
        long delay = action.triggerTick() - 900;
        System.out.printf("elapsed=%d now=%d write=%b remaining=%d expected=%d%n",
                elapsed, now, save, delay, 50 - elapsed);
        if (delay != 50 - elapsed || read.count() != 0 || action.priority() != TickPriority.HIGH) {
            throw new AssertionError("lost scheduled update state on unload");
        }
        if (elapsed == 0 && save) {
            throw new AssertionError("unnecessary write after time conversion");
        }
    }
}
