package cn.hotcoco.cocoheart.items;

import java.io.IOException;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/** 恢复新放置或替换的容器。由游戏自己解读区块，不猜测方块编号和位宽。 */
final class ContainerBlocks {
    private static final String STATE = "CocoHeartState";
    private static final com.mojang.serialization.Codec<PalettedContainer<BlockState>> PALETTE =
            PalettedContainer.codecRW(BlockState.CODEC, Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY),
                    Blocks.AIR.defaultBlockState(), null);

    private ContainerBlocks() {}

    static void restore(CompoundTag chunk, ChunkPos owner, BlockPos pos, CompoundTag data) throws IOException {
        if (ChunkPos.pack(pos) != owner.pack() || chunk.getInt("xPos").orElseThrow() != owner.x()
                || chunk.getInt("zPos").orElseThrow() != owner.z() || !at(data, pos)) {
            throw new IOException("Container location mismatch " + pos);
        }
        var blocks = chunk.getList("block_entities").orElseThrow();
        int found = -1;
        for (int i = 0; i < blocks.size(); i++) {
            var block = blocks.getCompound(i).orElseThrow();
            if (!at(block, pos)) continue;
            if (found >= 0) throw new IOException("Duplicate container " + pos);
            found = i;
        }
        if (!data.contains(STATE)) {
            // 老账本没有方块朝向等资料，只能更新确实存在的同类容器。
            if (found < 0) throw new IOException("Missing legacy container " + pos);
            ItemRecovery.restoreItems(blocks.getCompound(found).orElseThrow(), data);
            return;
        }
        var state = BlockState.CODEC.parse(NbtOps.INSTANCE, data.get(STATE)).getOrThrow();
        boolean removed = data.getBooleanOr("CocoHeartRemoved", false);
        if (removed) {
            if (!state.isAir() && !state.is(Blocks.WATER)) throw new IOException("Invalid removal state " + pos);
        } else {
            var type = BuiltInRegistries.BLOCK_ENTITY_TYPE.getValue(Identifier.parse(data.getString("id").orElseThrow()));
            if (type == null || !type.isValid(state)) throw new IOException("Container block mismatch " + pos);
        }

        CompoundTag section = null;
        for (var part : chunk.getList("sections").orElseThrow()) {
            var entry = (CompoundTag) part;
            if (entry.getByte("Y").orElseThrow() != (pos.getY() >> 4)) continue;
            if (section != null) throw new IOException("Duplicate section " + pos);
            section = entry;
        }
        // 全为空气的层可能从未写出。只创建目标层，不替换已有生物群系、方块或相邻层。
        int sectionY = pos.getY() >> 4;
        if (sectionY < Byte.MIN_VALUE || sectionY > Byte.MAX_VALUE) throw new IOException("Invalid section " + pos);
        if (section == null) {
            section = new CompoundTag();
            section.putByte("Y", (byte) sectionY);
            chunk.getList("sections").orElseThrow().add(section);
        }
        var states = section.contains("block_states")
                ? PALETTE.parse(NbtOps.INSTANCE, section.get("block_states")).getOrThrow()
                : new PalettedContainer<>(Blocks.AIR.defaultBlockState(), Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY));
        int x = pos.getX() & 15, y = pos.getY() & 15, z = pos.getZ() & 15;
        if (states.get(x, y, z) != state) {
            states.set(x, y, z, state);
            section.put("block_states", PALETTE.encodeStart(NbtOps.INSTANCE, states).getOrThrow());
            chunk.remove("Heightmaps");
            chunk.remove("isLightOn");
        }
        if (removed) {
            if (found >= 0) blocks.remove(found);
            return;
        }
        var restored = data.copy();
        restored.remove(STATE);
        if (found < 0) blocks.add(restored);
        else blocks.set(found, restored);
    }

    private static boolean at(CompoundTag tag, BlockPos pos) {
        return tag.getInt("x").orElseThrow() == pos.getX() && tag.getInt("y").orElseThrow() == pos.getY()
                && tag.getInt("z").orElseThrow() == pos.getZ();
    }
}
