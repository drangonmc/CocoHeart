package cn.hotcoco.cocoheart.verify;

import java.nio.file.Path;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 不经实体解码器，直接核对同一实体编号所保存的状态和朝向。 */
public final class DisplayDisk {
    private static final List<String> TYPES = List.of("minecraft:block_display", "minecraft:minecart",
            "minecraft:enderman", "minecraft:falling_block");
    private static final List<String> FIELDS = List.of("block_state", "DisplayState", "carriedBlockState", "BlockState");

    private static String value(Tag state) {
        if (state == null) return "empty";
        String name;
        if (state instanceof CompoundTag data) {
            name = data.getStringOr("id", data.getStringOr("Name", ""));
            var props = data.getCompound("properties").orElse(data.getCompoundOrEmpty("Properties"));
            if (name.equals("minecraft:oak_log") && props.getStringOr("axis", "").equals("x")) return "log";
        } else if (state instanceof StringTag text) {
            name = text.value();
        } else return "malformed";
        return switch (name) {
            case "hotcocodaily:calendar" -> "calendar";
            case "minecraft:air" -> "air";
            case "minecraft:sand" -> "sand";
            default -> "other";
        };
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        try (var regions = new RegionFileStorage(new RegionStorageInfo("trial", null, "entities"), Path.of("copy"), true)) {
            var data = regions.read(new ChunkPos(0, 0));
            if (data == null) throw new IllegalStateException("missing entities");
            for (Tag raw : data.getList("Entities").orElseThrow()) {
                var entity = (CompoundTag) raw;
                int i = TYPES.indexOf(entity.getStringOr("id", ""));
                if (i == -1) continue;
                var state = entity.get(FIELDS.get(i));
                String encoding = state == null ? "absent" : state instanceof StringTag ? "string"
                        : state instanceof CompoundTag compound && compound.contains("Name") ? "Name" : "id";
                System.out.println("DISPLAY_FILE " + i + " " + value(state) + " " + encoding + " "
                        + entity.read("UUID", UUIDUtil.CODEC).orElseThrow());
            }
            System.out.println("DISPLAY_VERSION " + data.getIntOr("DataVersion", -1));
        }
    }
}
