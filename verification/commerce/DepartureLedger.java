package cn.hotcoco.cocoheart.items;

import java.nio.file.Path;
import net.minecraft.nbt.CompoundTag;

/** 只读这次试验在关服之后、重开之前留下的副本，不能用文件大小代替记录数量。 */
public final class DepartureLedger {
    public static void main(String[] args) throws Exception {
        var rows = ItemJournal.read(Path.of("after-cut.dat")).getList("Records").orElseThrow();
        int removed = 0;
        for (var row : rows) {
            var data = ((CompoundTag) row).getCompound("Snapshot").orElseThrow();
            if (data.getBooleanOr("Entities", false) && data.getIntOr("X", 0) == 96 && data.getIntOr("Z", 1) == 0) {
                var edits = data.getCompound("Edits").orElseThrow();
                for (var id : edits.keySet()) {
                    if (!edits.getCompound(id).orElseThrow().getBooleanOr("CocoHeartDrop", true)) ++removed;
                }
            }
        }
        System.out.println("DEPARTURE_LEDGER rows=" + rows.size() + " removed=" + removed);
    }
}
