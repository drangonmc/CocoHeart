package cn.hotcoco.cocoheart.items;

import java.lang.ref.WeakReference;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecartContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueOutput;

/** 矿车连续过区块时，位置始终重写。货物每格都与上次独立副本一致才可共用只读数据。 */
public final class CartContents {
    private record Sample(List<ItemStack> slots, Tag encoded) {
        boolean matches(List<ItemStack> live) {
            if (slots.size() != live.size()) return false;
            for (int i = 0; i < live.size(); ++i) {
                if (!ItemStack.matches(slots.get(i), live.get(i))) return false;
            }
            return true;
        }
    }

    private WeakReference<Sample> previous;
    private ValueOutput reuse;

    public boolean reusing(ValueOutput destination) {
        return destination == reuse;
    }

    CompoundTag snapshot(AbstractMinecartContainer cart, TagValueOutput out) {
        var contents = cart.getItemStacks();
        var cached = previous == null ? null : previous.get();
        boolean same = cached != null && cached.matches(contents);
        if (same) reuse = out;
        try {
            if (!cart.save(out)) return null;
        } finally {
            reuse = null;
        }
        var result = out.buildResult();
        if (same) {
            result.put("Items", cached.encoded());
        } else if (result.contains("Items")) {
            var slots = contents.stream().map(ItemStack::copy).toList();
            previous = new WeakReference<>(new Sample(slots, result.get("Items")));
        } else {
            previous = null;
        }
        return result;
    }
}
