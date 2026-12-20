package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO.RegionFileType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 仅在测试世界的未载入位置写两条标记，模拟临时磁盘故障与新数据接手。 */
public final class ChunkRecoveryTrial extends JavaPlugin {
    private static final RegionFileType TYPE = RegionFileType.CHUNK_DATA;
    private static final int X = 32000;
    private static final int Z = -32000;

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        if (!"cocoheart_trial_io".equals(world.getName()) || !Bukkit.getIp().equals("127.0.0.1")
                || !Boolean.getBoolean("cocoheart.ioTrial")) {
            throw new IllegalStateException("Expected a private test world");
        }
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            try {
                runTrial(((CraftWorld) world).getHandle());
            } catch (IOException e) {
                throw new IllegalStateException("unexpected test IO failure", e);
            }
        }, 8);
    }

    private static void put(ServerLevel world, int x, int marker) {
        var tag = new CompoundTag();
        net.minecraft.nbt.NbtUtils.addCurrentDataVersion(tag);
        tag.putInt("xPos", x);
        tag.putInt("zPos", Z);
        tag.putInt("marker", marker);
        MoonriseRegionFileIO.scheduleSave(world, x, Z, tag, TYPE);
    }

    private static int read(ServerLevel world, int x) throws IOException {
        // 直接从区块文件读，不允许内存中的待重试数据冒充写入成功。
        var storage = MoonriseRegionFileIO.getControllerFor(world, TYPE).getCache();
        var tag = storage.read(new ChunkPos(x, Z));
        return tag == null ? -1 : tag.getIntOr("marker", -1);
    }

    private void runTrial(ServerLevel world) throws IOException {
        try {
            var field = net.minecraft.world.level.chunk.storage.RegionFileStorage.class.getDeclaredField("sync");
            field.setAccessible(true);
            for (var type : RegionFileType.values()) {
                var cache = MoonriseRegionFileIO.getControllerFor(world, type).getCache();
                getLogger().info("CHUNK_CHANNEL " + type + " sync=" + field.getBoolean(cache)
                        + " server=" + MinecraftServer.getServer().forceSynchronousWrites()
                        + " flag=" + Boolean.getBoolean("Paper.enable-sync-chunk-writes"));
            }
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("cannot verify region storage mode", error);
        }
        Path dir = MinecraftServer.getServer().storageSource.getDimensionPath(world.dimension()).resolve("region");
        Path blocked = Files.createDirectory(dir.resolve("r." + (X >> 5) + "." + (Z >> 5) + ".mca"));
        Path marker = Files.createFile(blocked.resolve("keep"));
        boolean reported = false;
        try {
            put(world, X, 23);
            put(world, X + 1, 41);
            MoonriseRegionFileIO.flush(world, TYPE);
            try {
                MoonriseRegionFileIO.flushRegionStorages(world, TYPE);
            } catch (IOException expected) {
                reported = true;
            }
        } finally {
            Files.delete(marker);
            Files.delete(blocked);
        }

        put(world, X + 1, 51);
        MoonriseRegionFileIO.flush(world, TYPE);
        MoonriseRegionFileIO.flushRegionStorages(world, TYPE);
        MoonriseRegionFileIO.flushRegionStorages(world, TYPE);
        int retried = read(world, X);
        int newest = read(world, X + 1);
        getLogger().info("CHUNK_RECOVERY_RESULT reported=" + reported + " recovered=" + retried + " latest=" + newest);
    }
}
