package cn.hotcoco.cocoheart.verify;

import net.minecraft.core.BlockPos;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;

/** 直接调用待测服务端的待办队列，不模拟地区合并，也不加载玩家世界。 */
public final class TickOrderCheck {
    private static final long DUE = 100;

    public static void main(String[] args) {
        boolean passed = true;
        for (long shift : new long[] {0, 7, -7}) {
            if (!checkShift(shift)) {
                passed = false;
            }
        }
        if (!passed) {
            System.exit(2);
        }
    }

    private static boolean checkShift(long shift) {
        var queue = new LevelChunkTicks<TickPriority>();
        var priorities = TickPriority.values();
        // 每件事在同一刻到期。故意让低优先级先排队，避免只按加入顺序也能通过。
        // type 保存原始等级作为独立标记，即使队列改写了 priority 也能核对。
        for (int i = priorities.length - 1; i >= 0; i--) {
            var priority = priorities[i];
            queue.schedule(new ScheduledTick<>(priority, position(i), DUE, priority, priorities.length - i));
        }

        queue.offsetTicks(shift);
        int changed = 0;
        int misplaced = 0;
        for (var expected : priorities) {
            var actual = queue.poll();
            if (actual == null || actual.triggerTick() != DUE + shift
                    || !actual.pos().equals(position(actual.type().ordinal()))
                    || actual.subTickOrder() != priorities.length - actual.type().ordinal()) {
                throw new IllegalStateException("队列丢失记录或更改了位置、到期时间、原始序号");
            }
            if (actual.priority() != actual.type()) {
                changed++;
            }
            if (actual.type() != expected) {
                misplaced++;
            }
        }
        if (queue.poll() != null) {
            throw new IllegalStateException("队列多出了记录");
        }
        System.out.printf("shift=%d entries=%d changed_priorities=%d misplaced_entries=%d%n",
                shift, priorities.length, changed, misplaced);
        return changed == 0 && misplaced == 0;
    }

    private static BlockPos position(int index) {
        return new BlockPos(index, 70, 1);
    }
}
