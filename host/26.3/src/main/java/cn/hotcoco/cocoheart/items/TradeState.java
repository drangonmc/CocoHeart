package cn.hotcoco.cocoheart.items;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.ValueInput;

/** 只在第一次升级时采纳旧版数据。损坏时保留原件并冻结这名玩家的交易，不影响进服。 */
public final class TradeState {
    public static final String KEY = "cocoheart:trade_state";
    private TradeState() {}

    public static CompoundTag load(ValueInput input) {
        // 按原始类型读取，避免将「存在但解码失败」误判成「从未有过这笔交易」。
        var raw = input.read(KEY, com.mojang.serialization.Codec.PASSTHROUGH);
        if (raw.isPresent()) {
            var value = raw.get().convert(net.minecraft.nbt.NbtOps.INSTANCE).getValue();
            if (value instanceof CompoundTag state) return state.copy();
            return freeze(value, KEY);
        }
        var old = input.read("BukkitValues", CompoundTag.CODEC).orElse(null);
        if (old == null || !old.contains(ItemHandoffs.TRADE_RECEIPTS)) return null;
        return convert(old);
    }

    static CompoundTag convert(CompoundTag data) {
        var legacy = data.getCompound(ItemHandoffs.TRADE_RECEIPTS);
        if (legacy.isPresent()) return legacy.get().copy();
        return freeze(data.get(ItemHandoffs.TRADE_RECEIPTS), ItemHandoffs.TRADE_RECEIPTS);
    }

    private static CompoundTag freeze(net.minecraft.nbt.Tag raw, String field) {
        var frozen = new CompoundTag();
        frozen.putBoolean("invalid", true);
        frozen.put("original", raw.copy());
        frozen.putString("invalidField", field);
        System.getLogger(TradeState.class.getName()).log(System.Logger.Level.WARNING,
                "CocoHeart: invalid " + field + ", trade blocked for affected player");
        return frozen;
    }
}
