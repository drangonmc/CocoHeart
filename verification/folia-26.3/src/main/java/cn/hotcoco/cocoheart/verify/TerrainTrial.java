package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.lang.reflect.InvocationTargetException;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 只在新建的远端测试区块做首次保存。高空层试验使用独立的内存数据。 */
public final class TerrainTrial extends JavaPlugin {
    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        if (!world.getName().equals("cocoheart_trial_terrain") || !Bukkit.getIp().equals("127.0.0.1")) {
            throw new IllegalStateException("isolated test required");
        }
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            world.setChunkForceLoaded(71, 12, true);
            world.getChunkAtAsync(71, 12, true).thenRun(() -> Bukkit.getRegionScheduler().run(this, world, 71, 12, ready -> {
                try {
                    var level = ((CraftWorld) world).getHandle();
                    var pos = new BlockPos(71 * 16 + 1, 260, 12 * 16 + 1);
                    var chunk = level.getChunkAt(pos);
                    var flag = chunk.getClass().getField("cocoheart$generatedHere");
                    boolean fresh = flag.getBoolean(chunk);
                    level.setBlock(pos, Blocks.BARREL.defaultBlockState(), 2);
                    level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(71, 12).save(false);
                    MoonriseRegionFileIO.flush(level);
                    boolean cleared = !flag.getBoolean(chunk);
                    boolean missing = sky(pos, false);
                    boolean light = sky(pos, true);
                    getLogger().info("WORLD_TRIAL_DONE terrain " + (fresh && cleared && missing && light ? "PASS" : "FAIL")
                            + " new=" + fresh + " cleared=" + cleared + " absent=" + missing + " lightOnly=" + light);
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException(failure);
                }
            }));
        }, 3);
    }

    private static boolean sky(BlockPos pos, boolean lightOnly) throws ReflectiveOperationException {
        var body = new CompoundTag();
        body.putInt("xPos", 71);
        body.putInt("zPos", 12);
        var sections = new ListTag();
        var other = new CompoundTag();
        other.putByte("Y", (byte) 0);
        other.putInt("sentinel", 27);
        sections.add(other);
        if (lightOnly) {
            var sky = new CompoundTag();
            sky.putByte("Y", (byte) 16);
            sky.putInt("untouched", 45);
            sections.add(sky);
        }
        body.put("sections", sections);
        body.put("block_entities", new ListTag());
        var block = new CompoundTag();
        block.putString("id", "minecraft:barrel");
        block.putInt("x", pos.getX());
        block.putInt("y", pos.getY());
        block.putInt("z", pos.getZ());
        block.store("CocoHeartState", BlockState.CODEC, Blocks.BARREL.defaultBlockState());
        var restore = Class.forName("cn.hotcoco.cocoheart.items.ContainerBlocks").getDeclaredMethod("restore",
                CompoundTag.class, ChunkPos.class, BlockPos.class, CompoundTag.class);
        restore.setAccessible(true);
        try {
            restore.invoke(null, body, new ChunkPos(71, 12), pos, block);
            restore.invoke(null, body, new ChunkPos(71, 12), pos, block);
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof java.io.IOException error && error.getMessage().contains("Missing section")) return false;
            throw failure;
        }
        return sections.size() == 2 && other.getIntOr("sentinel", 0) == 27
                && sections.getCompound(1).orElseThrow().contains("block_states")
                && (!lightOnly || sections.getCompound(1).orElseThrow().getIntOr("untouched", 0) == 45)
                && body.getListOrEmpty("block_entities").size() == 1;
    }
}
