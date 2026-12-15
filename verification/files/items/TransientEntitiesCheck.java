package cn.hotcoco.cocoheart.items;

import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

public final class TransientEntitiesCheck {
    public static void main(String[] args) {
        var leaving = UUID.randomUUID();
        var arriving = UUID.randomUUID();
        var old = UUID.randomUUID();
        var world = new CompoundTag();
        var all = new ListTag();
        world.put("Entities", all);
        all.add(entity(old, 3));
        all.add(entity(leaving, 17));
        all.add(entity(arriving, 6));
        all.add(entity(arriving, 11));
        var edits = new CompoundTag();
        var removed = new CompoundTag();
        removed.putString("CargoMove", "removed");
        edits.put(leaving.toString(), removed);
        edits.put(arriving.toString(), new CompoundTag());
        ItemHandoffs.reconcileTransient(world, edits);
        if (all.size() != 2 || !all.get(0).equals(entity(old, 3)) || !all.get(1).equals(entity(arriving, 11))) {
            throw new AssertionError("transient merge mismatch");
        }
        System.out.println("TRANSIENT_OK unchanged,departed,latest");
    }

    private static CompoundTag entity(UUID id, int count) {
        var tag = new CompoundTag();
        tag.store("UUID", UUIDUtil.CODEC, id);
        tag.putInt("count", count);
        return tag;
    }
}
