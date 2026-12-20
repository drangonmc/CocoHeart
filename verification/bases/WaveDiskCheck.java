package cn.hotcoco.cocoheart.verify;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 只在临时副本上解码。先认编号和每一格，不能拿总数相同当作物品归属一致。 */
public final class WaveDiskCheck {
    private static void require(boolean valid, String label) {
        if (!valid) throw new IllegalStateException("wave file mismatch: " + label);
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        int players = Integer.parseInt(args[0]);
        require(players >= 4 && players <= 200, "size");
        int deposited = 0;
        for (int actor = 0; actor < players; actor++) {
            require(!player(actor, ".dat"), "goods not returned");
            if (player(actor, ".dat_old")) deposited++;
        }
        try (var region = new RegionFileStorage(new RegionStorageInfo("trial", null, "chunk"), Path.of("region"), true)) {
            for (int site = 0; site < 4; site++) {
                int x = 1536 * (site + 1) + 15;
                hopper(region, x, site + 5);
                hopper(region, x + 1, 0);
            }
        }
        System.out.println("WAVE_DISK_OK " + players + " " + deposited);
    }

    private static boolean player(int actor, String extension) throws Exception {
        String name = String.format(Locale.ROOT, "CocoMill%03d", actor);
        UUID expected = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
        var file = Path.of("players", expected + extension);
        var player = NbtIo.readCompressed(file, NbtAccounter.create(8L * 1024 * 1024));
        require(player.read("UUID", UUIDUtil.CODEC).orElseThrow().equals(expected), "player");
        require(player.getIntOr("DataVersion", -1) == 5023, "version");
        var inventory = player.getList("Inventory").orElseThrow();
        var ender = player.getList("EnderItems").orElseThrow();
        boolean stored = !ender.isEmpty();
        require(ender.size() <= 1 && inventory.size() + ender.size() == 2, "slots");
        boolean token = false;
        boolean diamond = false;
        for (var raw : inventory) {
            var stack = (CompoundTag) raw;
            if (stack.getIntOr("Slot", -1) == 8) {
                require(!token, "duplicate token");
                item(stack, 8, "emerald", 1 + actor / 50);
                token = true;
            } else {
                require(!stored && !diamond, "duplicate goods");
                item(stack, 7, "diamond", 1 + actor % 50);
                diamond = true;
            }
        }
        if (stored) item(ender.getCompound(0).orElseThrow(), 0, "diamond", 1 + actor % 50);
        require(token && (stored != diamond), "missing property");
        return stored;
    }

    private static void item(CompoundTag stack, int slot, String type, int count) {
        require(stack.getIntOr("Slot", -1) == slot && stack.getStringOr("id", "").equals("minecraft:" + type)
                && stack.getIntOr("count", -1) == count && !stack.contains("components"), "item");
    }

    private static void hopper(RegionFileStorage region, int x, int expected) throws Exception {
        var chunk = region.read(new ChunkPos(x >> 4, 96));
        require(chunk != null && chunk.getIntOr("xPos", -1) == x >> 4 && chunk.getIntOr("zPos", -1) == 96, "chunk");
        int matches = 0;
        for (var raw : chunk.getList("block_entities").orElseThrow()) {
            var block = (CompoundTag) raw;
            if (block.getIntOr("x", 0) != x || block.getIntOr("z", 0) != 1544 || block.getIntOr("y", 0) != 78) continue;
            require(block.getStringOr("id", "").equals("minecraft:hopper") && ++matches == 1, "hopper");
            var list = block.getList("Items").orElseThrow();
            require(list.size() == (expected == 0 ? 0 : 1), "hopper slots");
            if (expected != 0) item(list.getCompound(0).orElseThrow(), 0, "diamond", expected);
        }
        require(matches == 1, "hopper missing");
    }
}
