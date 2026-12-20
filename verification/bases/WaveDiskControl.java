package cn.hotcoco.cocoheart.verify;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 只为开发测试构造数目相同、归属或位置错误的对照。不放进试验包。 */
public final class WaveDiskControl {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(".").toRealPath();
        if (!Files.readString(root.resolve("new-copy.trial")).equals(root.getFileName().toString())
                || !root.getParent().getFileName().toString().startsWith("wave-control-")) {
            throw new IllegalStateException("fresh test copy required");
        }
        SharedConstants.tryDetectVersion();
        switch (args[0]) {
            case "owner" -> exchangeDiamonds();
            case "hopper" -> moveSlot();
            default -> throw new IllegalArgumentException("control");
        }
    }

    private static Path player(int actor) {
        String name = "OfflinePlayer:CocoMill00" + actor;
        return Path.of("players", UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)) + ".dat");
    }

    private static CompoundTag diamond(CompoundTag player) {
        for (var raw : player.getList("Inventory").orElseThrow()) {
            var stack = (CompoundTag) raw;
            if (stack.getIntOr("Slot", -1) == 7 && "minecraft:diamond".equals(stack.getStringOr("id", ""))) {
                return stack;
            }
        }
        throw new IllegalStateException("missing diamonds");
    }

    private static void exchangeDiamonds() throws Exception {
        var first = NbtIo.readCompressed(player(0), NbtAccounter.create(8L * 1024 * 1024));
        var second = NbtIo.readCompressed(player(1), NbtAccounter.create(8L * 1024 * 1024));
        if (diamond(first).getIntOr("count", -1) != 1 || diamond(second).getIntOr("count", -1) != 2) {
            throw new IllegalStateException("wrong initial contents");
        }
        diamond(first).putInt("count", 2);
        diamond(second).putInt("count", 1);
        NbtIo.writeCompressed(first, player(0));
        NbtIo.writeCompressed(second, player(1));
        if (diamond(NbtIo.readCompressed(player(0), NbtAccounter.create(8L * 1024 * 1024))).getIntOr("count", -1) != 2
                || diamond(NbtIo.readCompressed(player(1), NbtAccounter.create(8L * 1024 * 1024))).getIntOr("count", -1) != 1) {
            throw new IllegalStateException("control not saved");
        }
        System.out.println("CONTROL_OWNER 1 2 2 1");
    }

    private static CompoundTag hopper(CompoundTag chunk) {
        for (var raw : chunk.getList("block_entities").orElseThrow()) {
            var block = (CompoundTag) raw;
            if (block.getIntOr("x", 0) == 1551 && block.getIntOr("z", 0) == 1544 && block.getIntOr("y", 0) == 78
                    && "minecraft:hopper".equals(block.getStringOr("id", ""))) {
                return block.getList("Items").orElseThrow().getCompound(0).orElseThrow();
            }
        }
        throw new IllegalStateException("missing hopper");
    }

    private static void moveSlot() throws Exception {
        var info = new RegionStorageInfo("trial", null, "chunk");
        var pos = new ChunkPos(96, 96);
        try (var region = new RegionFileStorage(info, Path.of("region"), true)) {
            var chunk = region.read(pos);
            var stack = hopper(chunk);
            if (stack.getIntOr("Slot", -1) != 0 || stack.getIntOr("count", -1) != 5) {
                throw new IllegalStateException("wrong initial hopper");
            }
            stack.putByte("Slot", (byte) 1);
            region.write(pos, chunk);
            region.flush();
        }
        try (var region = new RegionFileStorage(info, Path.of("region"), true)) {
            var actual = hopper(region.read(pos));
            if (actual.getIntOr("Slot", -1) != 1 || actual.getIntOr("count", -1) != 5) {
                throw new IllegalStateException("control not saved");
            }
        }
        System.out.println("CONTROL_HOPPER 0 1 5");
    }
}
