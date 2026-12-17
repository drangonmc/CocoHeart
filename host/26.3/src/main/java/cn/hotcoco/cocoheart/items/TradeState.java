package cn.hotcoco.cocoheart.items;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.ValueInput;

/** 只在第一次升级时采纳旧版数据。损坏时保留原件并冻结这名玩家的交易，不影响进服。 */
public final class TradeState {
    public static final String KEY = "cocoheart:trade_state";
    private TradeState() {}

    public static CompoundTag load(ValueInput input) {
        var state = input.read(KEY, CompoundTag.CODEC);
        if (state.isPresent()) return state.get().copy();
        var old = input.read("BukkitValues", CompoundTag.CODEC).orElse(null);
        if (old == null || !old.contains(ItemHandoffs.TRADE_RECEIPTS)) return null;
        return convert(old);
    }

    static CompoundTag convert(CompoundTag data) {
        var legacy = data.getCompound(ItemHandoffs.TRADE_RECEIPTS);
        if (legacy.isPresent()) return legacy.get().copy();
        var frozen = new CompoundTag();
        frozen.putBoolean("invalid", true);
        frozen.put("original", data.get(ItemHandoffs.TRADE_RECEIPTS).copy());
        System.getLogger(TradeState.class.getName()).log(System.Logger.Level.WARNING,
                "CocoHeart: invalid legacy receipt, trade blocked for affected player");
        return frozen;
    }
}
