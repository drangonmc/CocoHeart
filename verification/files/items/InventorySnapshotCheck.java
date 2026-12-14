package cn.hotcoco.cocoheart.items;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;

/** 模拟同一区块内多个容器的连环交接，保留每次写入时看到的原始对象，检查版本间没有串改。 */
public final class InventorySnapshotCheck {
    public static void main(String[] args) throws IOException {
        var writes = new ArrayList<Map<String, SaveGroups.Image<CompoundTag>>>();
        var book = new SaveGroups<CompoundTag>(writes::add, ItemHandoffs::combine);
        var first = chunk(false);
        for (int i = 0; i < 96; ++i) edits(first).put("box" + i, inventory(1 + i % 64));
        var entities = chunk(true);
        var boat = inventory(4);
        boat.putString("id", "minecraft:chest_boat");
        boat.putInt("x", 392);
        var arrival = new CompoundTag();
        arrival.putString("CargoMove", "arrived");
        arrival.put("CargoSnapshot", boat);
        edits(entities).put("boat", arrival);
        edits(entities).put("cart", inventory(9));

        book.record(Map.of("storage", first, "vehicles", entities));
        var original = book.prepare("storage");
        var oldVehicleVersion = book.prepare("vehicles");
        var firstBefore = first.copy();
        var boatsBefore = entities.copy();

        var second = chunk(false);
        edits(second).put("box7", inventory(20));
        edits(second).put("box23", inventory(16));
        var transfer = singleBoat(6);
        book.record(Map.of("storage", second, "vehicles", transfer));
        book.acknowledge("storage", original);
        book.acknowledge("vehicles", oldVehicleVersion);
        var latest = book.prepare("storage");
        require(!original.equals(latest) && writes.size() == 2, "late save retired the new batch");
        var stored = writes.getLast().get("storage").value();
        var savedBoat = writes.getLast().get("vehicles").value();
        require(stored != first && edits(stored) != edits(first), "writable root shared");
        for (int i = 0; i < 96; ++i) {
            var box = "box" + i;
            var actual = edits(stored).getCompound(box).orElseThrow();
            if (i == 7 || i == 23) {
                require(actual.equals(inventory(i == 7 ? 20 : 16)), "wrong updated slot");
            } else {
                require(actual == edits(first).get(box) && actual.equals(inventory(1 + i % 64)), "unchanged box copied or lost");
            }
        }
        var after = snapshot(savedBoat);
        require(after != boat && after.getIntOr("x", 0) == 392
                && "minecraft:chest_boat".equals(after.getStringOr("id", ""))
                && after.get("Items").equals(inventory(6).get("Items")), "boat lost identity or contents");
        require(edits(savedBoat).get("cart").equals(inventory(9)), "unrelated cart affected");
        var middleBefore = savedBoat.copy();

        var emptied = chunk(true);
        edits(emptied).put("boat", new CompoundTag());
        book.record(Map.of("vehicles", emptied));
        book.prepare("vehicles");
        require(!snapshot(writes.getLast().get("vehicles").value()).contains("Items"), "empty cargo resurrected");
        var left = chunk(true);
        var removal = new CompoundTag();
        removal.putString("CargoMove", "removed");
        edits(left).put("boat", removal);
        book.record(Map.of("vehicles", left));
        book.prepare("vehicles");
        require(edits(writes.getLast().get("vehicles").value()).get("boat").equals(removal), "departure ignored");
        require(writes.getFirst().get("storage").value().equals(firstBefore)
                && writes.getFirst().get("vehicles").value().equals(boatsBefore)
                && writes.get(1).get("vehicles").value().equals(middleBefore), "older checkpoint mutated");
        require(transfer.equals(singleBoat(6)) && edits(second).size() == 2, "input changed");

        var user = new CompoundTag();
        user.putString("Player", "sample");
        require(ItemHandoffs.combine(new CompoundTag(), user) == user, "player replacement changed");
        System.out.println("INVENTORY_SNAPSHOTS_OK boxes=96 writes=4 cargo=add,empty,remove");
    }

    private static CompoundTag singleBoat(int count) {
        var chunk = chunk(true);
        edits(chunk).put("boat", inventory(count));
        return chunk;
    }

    private static CompoundTag inventory(int count) {
        var slot = new CompoundTag();
        slot.putInt("Slot", 3);
        slot.putString("id", "minecraft:diamond");
        slot.putInt("count", count);
        var items = new ListTag();
        items.add(slot);
        var result = new CompoundTag();
        result.put("Items", items);
        return result;
    }

    private static CompoundTag chunk(boolean entities) {
        var tag = new CompoundTag();
        tag.putBoolean("Entities", entities);
        tag.putString("Dimension", "minecraft:overworld");
        tag.put("Edits", new CompoundTag());
        return tag;
    }

    private static CompoundTag edits(CompoundTag address) {
        return address.getCompound("Edits").orElseThrow();
    }

    private static CompoundTag snapshot(CompoundTag address) {
        return edits(address).getCompound("boat").orElseThrow().getCompound("CargoSnapshot").orElseThrow();
    }

    private static void require(boolean value, String problem) {
        if (!value) throw new AssertionError(problem);
    }
}
