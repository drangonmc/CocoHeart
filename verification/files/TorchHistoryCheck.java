package cn.hotcoco.cocoheart.verify;

import java.util.ArrayDeque;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.RedstoneTorchBlock.Toggle;

public final class TorchHistoryCheck {
    public static void main(String[] args) {
        // 以时刻 100 为准，39 已过期，40 仍在窗口内。相同时刻保留两条。
        var expired = new Toggle(BlockPos.ZERO, 89);
        var edge = new Toggle(BlockPos.ZERO, 40);
        var tie = new Toggle(BlockPos.ZERO, 90);
        var fresh = new Toggle(BlockPos.ZERO, 41);
        var newest = new Toggle(BlockPos.ZERO, 150);
        var local = new ArrayDeque<>(List.of(edge, fresh));
        var arriving = new ArrayDeque<>(List.of(expired, tie, newest));
        var merged = Toggle.cocoheart$mergeHistory(local, arriving, -50);
        if (!List.copyOf(merged).equals(List.of(expired, edge, tie, fresh, newest))) {
            throw new AssertionError("negative offset / equal time");
        }
        var shifted = Toggle.cocoheart$mergeHistory(null, merged, 20);
        var early = new Toggle(BlockPos.ZERO, 59);
        var late = new Toggle(BlockPos.ZERO, 121);
        var again = Toggle.cocoheart$mergeHistory(new ArrayDeque<>(List.of(early, late)), shifted, 0);
        if (!List.copyOf(again).equals(List.of(early, expired, edge, tie, fresh, newest, late))) {
            throw new AssertionError("repeat merge / positive offset");
        }
        System.out.println("TORCH_HISTORY_OK");
    }
}
