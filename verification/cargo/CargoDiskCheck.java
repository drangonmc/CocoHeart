package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 只读试验控制器复制的实体区块，不能让游戏加载时的去重掩盖同编号的独立乘客。 */
public final class CargoDiskCheck {
    private static UUID boat;
    private static UUID pig;

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        boat = UUID.fromString(args[0]);
        pig = UUID.fromString(args[1]);
        for (String world : new String[]{"overworld", "the_end"}) {
            Path root = Path.of(world);
            if (!Files.isDirectory(root)) throw new IllegalStateException("missing copy");
            try (var region = new RegionFileStorage(new RegionStorageInfo("trial", null, "entities"), root, true)) {
                for (int x : world.equals("overworld") ? new int[]{0, 1} : new int[]{8}) {
                    var entry = region.read(new ChunkPos(x, 0));
                    if (entry == null) continue;
                    for (var tag : entry.getListOrEmpty("Entities")) {
                        inspect(world, x, (CompoundTag) tag, false);
                    }
                }
            }
        }
        System.out.println("CARGO_DISK_OK");
    }

    private static void inspect(String world, int x, CompoundTag entity, boolean riding) {
        var id = entity.read("UUID", UUIDUtil.CODEC).orElse(null);
        boolean isBoat = boat.equals(id);
        if (isBoat) {
            if (!entity.getStringOr("id", "").equals("minecraft:oak_chest_boat")) throw new IllegalStateException("boat type");
            var slots = entity.getListOrEmpty("Items");
            if (slots.size() != 1) throw new IllegalStateException("extra or absent item");
            var stack = slots.getCompound(0).orElseThrow();
            if (stack.getIntOr("Slot", -1) != 5 || !"minecraft:diamond".equals(stack.getStringOr("id", ""))
                    || stack.getIntOr("count", 0) != 17) throw new IllegalStateException("wrong cargo " + stack);
            System.out.println("CARGO_DISK " + world + " " + x + " boat");
        }
        if (pig.equals(id)) {
            if (!entity.getStringOr("id", "").equals("minecraft:pig")) throw new IllegalStateException("pig type");
            var pos = entity.getList("Pos").orElseThrow();
            System.out.println("CARGO_PIG_POS " + pos.getDouble(0).orElseThrow() + " " + pos.getDouble(2).orElseThrow());
            System.out.println("CARGO_DISK " + world + " " + x + " " + (riding ? "riding" : "loose"));
        }
        for (var child : entity.getListOrEmpty("Passengers")) {
            inspect(world, x, (CompoundTag) child, isBoat);
        }
    }
}
