package cn.hotcoco.cocoheart.verify;

import com.google.gson.Gson;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/** 停服后从三份独立玩家档读取，验证同一人、原位置、格位以及实际挖八块石头的磨损。 */
public final class FirstDayBackpack {
    public static void main(String[] args) throws Exception {
        if (args.length != 4) throw new IllegalArgumentException("expected player and three saves");
        UUID actor = UUID.fromString(args[0]);
        var first = load(args[1], actor);
        for (int i = 2; i <= 3; i++) {
            var next = load(args[i], actor);
            if (!first.getList("Pos").orElseThrow().equals(next.getList("Pos").orElseThrow())) {
                throw new IllegalStateException("changed player position");
            }
        }
        var hotbar = new TreeMap<Integer, String>();
        int damage = -1;
        for (var raw : first.getList("Inventory").orElseThrow()) {
            var stack = (CompoundTag) raw;
            int slot = stack.getIntOr("Slot", -1);
            hotbar.put(slot + 1, stack.getStringOr("id", "") + " x" + stack.getIntOr("count", -1));
            if (slot == 7) damage = stack.getCompound("components").orElseThrow().getIntOr("minecraft:damage", -1);
        }
        System.out.println("DAY_BACKPACK_OK " + new Gson().toJson(java.util.Map.of("hotbar", hotbar, "pickDamage", damage)));
    }

    private static CompoundTag load(String path, UUID actor) throws Exception {
        var data = NbtIo.readCompressed(Path.of(path), NbtAccounter.create(8L * 1024 * 1024));
        var slots = data.getList("Inventory").orElseThrow();
        if (!actor.equals(data.read("UUID", UUIDUtil.CODEC).orElseThrow())
                || !"minecraft:overworld".equals(data.getStringOr("Dimension", ""))
                || data.getIntOr("playerGameType", -1) != 0 || data.getFloatOr("Health", 0) <= 0
                || data.getList("Pos").orElseThrow().size() != 3
                || !data.getList("EnderItems").orElseThrow().isEmpty() || slots.size() != 3) {
            throw new IllegalStateException("unexpected player save");
        }
        var seen = new java.util.HashSet<Integer>();
        for (var raw : slots) {
            var stack = (CompoundTag) raw;
            int index = stack.getIntOr("Slot", -1);
            String id = switch (index) {
                case 6 -> "minecraft:stick";
                case 7 -> "minecraft:wooden_pickaxe";
                case 8 -> "minecraft:oak_planks";
                default -> throw new IllegalStateException("unexpected hotbar slot");
            };
            if (!seen.add(index) || !id.equals(stack.getStringOr("id", ""))
                    || stack.getIntOr("count", -1) != (index == 6 ? 2 : 1)
                    || (index == 7 && stack.getCompound("components").orElseThrow().getIntOr("minecraft:damage", -1) != 8)) {
                throw new IllegalStateException("changed hotbar item");
            }
        }
        return data;
    }
}
