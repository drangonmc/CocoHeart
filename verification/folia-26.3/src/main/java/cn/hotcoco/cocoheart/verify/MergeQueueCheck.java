package cn.hotcoco.cocoheart.verify;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;

/** 直接运行游戏的交接、到期和存档逻辑。依赖真实世界的新增动作由开服测试覆盖。 */
public final class MergeQueueCheck {
    private static final BlockPos LEFT = new BlockPos(-31, 85, -17);
    private static final BlockPos RIGHT = new BlockPos(33, 85, 17);
    private static final String KIND = "sample";

    public static void main(String[] args) {
        checkEmptyAndDuplicate();
        checkPacking();
        for (boolean blocks : List.of(true, false)) {
            checkMerge(blocks, 0);
            checkMerge(blocks, 40);
            checkMerge(blocks, -40);
        }
        System.out.println("MERGE_OK empty duplicate save reload pending blocks=3 fluids=3");
    }

    private static void checkEmptyAndDuplicate() {
        var queue = new LevelChunkTicks<String>();
        queue.offsetTicks(8);
        require(queue.count() == 0, "空队列产生了动作");
        queue.schedule(tick(LEFT, 100, TickPriority.HIGH, 7));
        queue.offsetTicks(17);
        queue.offsetTicks(-11);
        queue.schedule(tick(LEFT, 90, TickPriority.LOW, 8));
        require(queue.count() == 1 && queue.hasScheduledTick(LEFT, KIND), "交接后重复排队");
        var result = queue.poll();
        require(result.triggerTick() == 106 && result.subTickOrder() == 7, "连续交接改变了时间或序号");
        require(result.priority() == TickPriority.HIGH, "连续交接改变了优先级");
        require(!queue.hasScheduledTick(LEFT, KIND), "处理后残留旧记录");
        queue.schedule(tick(LEFT, 200, TickPriority.LOW, 9));
        require(queue.count() == 1 && queue.poll().triggerTick() == 200, "无法再次排队");
    }

    private static void checkPacking() {
        var queue = new LevelChunkTicks<String>();
        queue.schedule(tick(LEFT, 120, TickPriority.LOW, 10));
        queue.schedule(tick(LEFT.above(), 120, TickPriority.HIGH, 12));
        queue.schedule(tick(LEFT.below(), 120, TickPriority.HIGH, 11));
        var expected = queue.pack(100);
        queue.offsetTicks(-30);
        var saved = queue.pack(70);
        require(expected.equals(saved), "剩余时间、优先级或存档顺序改变");

        var restored = new LevelChunkTicks<>(saved);
        restored.offsetTicks(33); // 未载入的存档只记录剩余时间，不能再平移一次。
        restored.unpack(900);
        for (var pos : List.of(LEFT.below(), LEFT.above(), LEFT)) {
            var tick = restored.poll();
            require(pos.equals(tick.pos()) && tick.triggerTick() == 920, "重新读档时序错误");
        }
        require(restored.count() == 0, "读档后重复排队");
    }

    private static void checkMerge(boolean blocks, long offset) {
        // 在交给世界之前先填好队列，因此这里无需虚构一个运行中的世界。
        var source = new LevelTicks<String>(key -> true, null, blocks);
        var destination = new LevelTicks<String>(key -> true, null, blocks);
        var left = new LevelChunkTicks<String>();
        var right = new LevelChunkTicks<String>();
        var local = new LevelChunkTicks<String>();
        left.schedule(tick(LEFT, 100, TickPriority.LOW, 1));
        left.schedule(tick(LEFT.above(), 100, TickPriority.HIGH, 3));
        right.schedule(tick(RIGHT, 100, TickPriority.HIGH, 2));
        local.schedule(tick(BlockPos.ZERO, 100 + offset, TickPriority.NORMAL, 4));
        source.addContainer(new ChunkPos(-2, -2), left);
        source.addContainer(new ChunkPos(2, 1), right);
        destination.addContainer(new ChunkPos(0, 0), local);
        source.merge(destination, offset);

        List<BlockPos> actual = new ArrayList<>();
        destination.tick(99 + offset, 10, (pos, kind) -> actual.add(pos));
        require(actual.isEmpty(), "提前执行");
        for (var expected : List.of(RIGHT, LEFT.above(), BlockPos.ZERO, LEFT)) {
            int before = actual.size();
            destination.tick(100 + offset, 1, (pos, kind) -> actual.add(pos));
            require(actual.size() == before + 1 && actual.get(before).equals(expected),
                    "每轮只允许一个动作时，跨区块顺序错误 " + actual);
        }
        destination.tick(200 + offset, 10, (pos, kind) -> actual.add(pos));
        require(actual.size() == 4, "已处理的动作再次执行");
    }

    private static ScheduledTick<String> tick(BlockPos pos, long time, TickPriority priority, long order) {
        return new ScheduledTick<>(KIND, pos, time, priority, order);
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
