package cn.hotcoco.cocoheart.verify;

import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 中断后只查复制的文件。玩家必须已拿到货或放完料，区块仍须是操作前的内容。 */
public final class MachineRelayDisk {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        var player = NbtIo.readCompressed(Path.of("player.dat"), NbtAccounter.create(16L * 1024 * 1024));
        require(player.read("UUID", UUIDUtil.CODEC).orElseThrow().equals(UUID.fromString(args[1])), "actor");
        require(!player.contains("cocoheart:cursor"), "cursor");
        var inventory = player.getList("Inventory").orElseThrow();
        var pos = player.getList("Pos").orElseThrow();
        var below = BlockPos.containing(pos.getDouble(0).orElseThrow(), pos.getDouble(1).orElseThrow(),
                pos.getDouble(2).orElseThrow()).east();
        try (var region = new RegionFileStorage(new RegionStorageInfo("trial", null, "chunk"), Path.of("region"), true)) {
            var chunk = region.read(new ChunkPos(below.getX() >> 4, below.getZ() >> 4));
            require(chunk != null, "missing machine chunk");
            switch (args[0]) {
                case "hopper" -> {
                    stack(inventory, 8, "diamond", 1);
                    stack(items(chunk, below.above(), "barrel"), 5, "diamond", 64);
                    require(items(chunk, below, "hopper").isEmpty(), "hopper");
                }
                case "crafter" -> {
                    stack(inventory, 8, "oak_planks", 4);
                    stack(items(chunk, below.above(), "crafter"), 0, "oak_log", 2);
                    require(items(chunk, below, "barrel").isEmpty(), "barrel");
                }
                case "cancel" -> {
                    require(inventory.isEmpty(), "materials not deposited");
                    require(items(chunk, below, "crafter").isEmpty(), "machine already saved");
                }
                case "clear", "replace", "sentinel", "normal" -> {
                    stack(inventory, 8, "emerald", 13);
                    stack(items(chunk, below, "barrel"), 1, "emerald", 13);
                    stack(items(chunk, below.above(), "barrel"), 0, "iron_ingot", 5);
                }
                default -> throw new IllegalArgumentException("scenario");
            }
        }
        System.out.println("MACHINE_DISK_OK player=new chunk=old");
    }

    private static ListTag items(CompoundTag chunk, BlockPos pos, String type) {
        CompoundTag found = null;
        for (var raw : chunk.getList("block_entities").orElseThrow()) {
            var block = (CompoundTag) raw;
            if (pos.getX() != block.getInt("x").orElseThrow() || pos.getY() != block.getInt("y").orElseThrow()
                    || pos.getZ() != block.getInt("z").orElseThrow()) continue;
            require(found == null && block.getStringOr("id", "").equals("minecraft:" + type), type);
            found = block;
        }
        require(found != null && !found.contains("LootTable"), type);
        return found.getList("Items").orElseThrow();
    }

    private static void stack(ListTag stacks, int slot, String type, int count) {
        require(stacks.size() == 1, "other stacks");
        var item = stacks.getCompound(0).orElseThrow();
        require(item.getIntOr("Slot", -1) == slot && item.getStringOr("id", "").equals("minecraft:" + type)
                && item.getIntOr("count", -1) == count, type);
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new IllegalStateException("machine disk mismatch: " + label);
    }
}
