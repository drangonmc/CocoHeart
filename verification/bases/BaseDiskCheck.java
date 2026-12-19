package cn.hotcoco.cocoheart.verify;

import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 只在停服后复制出来的试验区块中，核对八座熔炉、输入箱、漏斗和产物桶。 */
public final class BaseDiskCheck {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        try (var store = new RegionFileStorage(new RegionStorageInfo("trial", null, "chunk"), Path.of("copied"), true)) {
            for (int base = 0; base < 4; base++) {
                for (int lane = 0; lane < 2; lane++) {
                    int x = 1536 * (base + 1) + 14 + lane * 16;
                    var chunk = store.read(new ChunkPos(x >> 4, 97));
                    if (chunk == null) throw new IllegalStateException("missing chunk");
                    var blocks = new CompoundTag[5];
                    for (var raw : chunk.getListOrEmpty("block_entities")) {
                        var data = (CompoundTag) raw;
                        if (data.getIntOr("x", 0) != x || data.getIntOr("z", 0) != 1552) continue;
                        int slot = data.getIntOr("y", 0) - 75;
                        if (slot < 0 || slot >= blocks.length) continue;
                        if (blocks[slot] != null) throw new IllegalStateException("duplicate");
                        blocks[slot] = data;
                    }
                    String[] names = {"barrel", "hopper", "furnace", "hopper", "chest"};
                    for (int i = 0; i < blocks.length; i++) {
                        if (blocks[i] == null || !("minecraft:" + names[i]).equals(blocks[i].getStringOr("id", ""))) {
                            throw new IllegalStateException("wrong fixture block");
                        }
                        if (i != 0 && i != 2 && !blocks[i].getListOrEmpty("Items").isEmpty()) {
                            throw new IllegalStateException("input or hopper not empty");
                        }
                    }
                    var furnace = blocks[2];
                    System.out.println("BASE_DISK " + base + " " + lane + " "
                            + furnace.getIntOr("lit_total_time", -1) + " " + furnace.getIntOr("lit_time_remaining", -1)
                            + " " + furnace.getIntOr("cooking_time_spent", -1) + " "
                            + items(furnace, "cactus") + " " + items(blocks[0], "green_dye"));
                }
            }
        }
    }

    private static int items(CompoundTag data, String type) {
        var slots = data.getListOrEmpty("Items");
        if (slots.isEmpty()) return 0;
        var first = slots.getCompound(0).orElseThrow();
        if (slots.size() != 1 || first.getIntOr("Slot", -1) != 0
                || !("minecraft:" + type).equals(first.getStringOr("id", ""))) {
            throw new IllegalStateException("wrong item or slot");
        }
        return first.getInt("count").orElseThrow();
    }
}
