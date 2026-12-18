package cn.hotcoco.cocoheart.items;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;

public final class ReceiptFieldCheck {
    private static CompoundTag load(CompoundTag data) {
        var access = HolderLookup.Provider.create(java.util.stream.Stream.empty());
        return TradeState.load(TagValueInput.create(ProblemReporter.DISCARDING, access, data));
    }

    public static void main(String[] args) {
        var data = new CompoundTag();
        if (load(data) != null) throw new AssertionError("first login");
        var old = new CompoundTag();
        old.putString("entry", "old");
        var bukkit = new CompoundTag();
        bukkit.put(ItemHandoffs.TRADE_RECEIPTS, old);
        data.put("BukkitValues", bukkit);
        if (!old.equals(load(data))) throw new AssertionError("upgrade");
        var current = new CompoundTag();
        current.putString("entry", "current");
        data.put(TradeState.KEY, current);
        if (!current.equals(load(data))) throw new AssertionError("priority");
        data.putInt(TradeState.KEY, 42);
        for (int i = 0; i < 2; ++i) {
            var frozen = load(data);
            if (!frozen.getBooleanOr("invalid", false) || frozen.getIntOr("original", 0) != 42) throw new AssertionError("corruption");
            data.remove("BukkitValues");
        }
        System.out.println("PRIVATE_FIELD_OK first upgrade current damaged damagedWithLegacy");
    }
}
