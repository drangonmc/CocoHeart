package cn.hotcoco.cocoheart.verify;

import java.nio.file.Path;
import java.util.TreeSet;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 只向离线复制的单份文件查询。查实际引用的每个单元，未使用的字典项不计数。 */
public final class CalendarDisk {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        try (var region = new RegionFileStorage(new RegionStorageInfo("trial", null, "chunk"), Path.of("copied"), true)) {
            CompoundTag chunk = region.read(new ChunkPos(0, 0));
            int count = 0, stored = 0, other = 0, control = 0;
            var parts = new TreeSet<Integer>();
            var facings = new TreeSet<String>();
            for (var section : chunk.getListOrEmpty("sections")) {
                var data = (CompoundTag) section;
                if (data.getIntOr("Y", -100) != 4) continue;
                var states = data.getCompoundOrEmpty("block_states");
                var palette = states.getListOrEmpty("palette");
                if (palette.isEmpty()) throw new IllegalStateException("empty block palette");
                int width = Math.max(4, Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1));
                int per = 64 / width;
                long[] bits = states.getLongArray("data").orElse(new long[0]);
                if (palette.size() > 1 && bits.length != (4095 / per + 1)) throw new IllegalStateException("section length");
                for (int i = 0; i < 4096; i++) {
                    int idx = palette.size() == 1 ? 0 : (int) (bits[i / per] >>> (width * (i % per)) & ((1L << width) - 1));
                    if (palette.get(idx) instanceof net.minecraft.nbt.StringTag literal) {
                        if (literal.value().equals("hotcocodaily:calendar")) throw new IllegalStateException("calendar missing state");
                        continue;
                    }
                    var entry = palette.getCompound(idx).orElseThrow();
                    if (entry.getStringOr("id", entry.getStringOr("Name", "")).equals("hotcocodaily:calendar")) {
                        var properties = entry.getCompound(entry.contains("id") ? "properties" : "Properties").orElseThrow();
                        int part = Integer.parseInt(properties.getString("part").orElseThrow());
                        String facing = properties.getString("facing").orElseThrow();
                        int step = part == 0 ? 0 : (part - 1) % 3 - 1;
                        int x = 8 + ("south".equals(facing) ? step : "north".equals(facing) ? -step : 0);
                        int z = 8 + ("east".equals(facing) ? -step : "west".equals(facing) ? step : 0);
                        int y = 2 + (part == 0 ? 0 : 1 + (part - 1) / 3);
                        if (part < 0 || part > 9 || x != (i & 15) || z != (i >> 4 & 15) || y != i >> 8 || !parts.add(part)) {
                            throw new IllegalStateException("calendar cells do not match the original placement");
                        }
                        facings.add(facing);
                        count++;
                    }
                }
            }
            int barrels = 0;
            for (var raw : chunk.getListOrEmpty("block_entities")) {
                var tag = (CompoundTag) raw;
                if (tag.getIntOr("x", -1) != 10 || tag.getIntOr("z", -1) != 6 || tag.getIntOr("y", 0) != 66) continue;
                if (!"minecraft:barrel".equals(tag.getStringOr("id", ""))) throw new IllegalStateException("barrel type");
                barrels++;
                for (var item : tag.getListOrEmpty("Items")) {
                    var slot = (CompoundTag) item;
                    int index = slot.getIntOr("Slot", -1);
                    if (index == 6 && "hotcocodaily:calendar".equals(slot.getStringOr("id", ""))) {
                        stored += slot.getInt("count").orElseThrow();
                    } else if (index == 15 && "minecraft:emerald".equals(slot.getStringOr("id", ""))) {
                        control += slot.getInt("count").orElseThrow();
                    } else other++;
                }
            }
            if (barrels != 1 || facings.size() > 1) throw new IllegalStateException("wrong fixture");
            System.out.println("CALENDAR_DISK cells=" + count + " states=" + parts.size() + " stored=" + stored
                    + " marker=" + control + " others=" + other + " dataVersion=" + chunk.getIntOr("DataVersion", -1));
        }
    }
}
