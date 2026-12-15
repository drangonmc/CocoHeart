package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 用不可轻易压缩的测试字节核对超出普通扇区容量时的实际存取，不接触任何玩家存档。 */
public final class LargeRegionCheck {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        var dir = Files.createTempDirectory(Path.of("."), "large-region-");
        var location = new ChunkPos(-7, 2);
        var storageInfo = new RegionStorageInfo("trial", null, "cocoheart_large");
        byte[] payload = new byte[1536 * 1024];
        new Random(263L).nextBytes(payload);
        var original = new CompoundTag();
        original.putByteArray("fixture", payload);
        try (var region = new RegionFileStorage(storageInfo, dir, true)) {
            var staged = region.moonrise$startWrite(location.x(), location.z(), original);
            region.moonrise$finishWrite(location.x(), location.z(), staged);
            region.flush();
        }
        if (Files.size(dir.resolve("c.-7.2.mcc")) <= 1024 * 1024) throw new AssertionError("not external");
        try (var region = new RegionFileStorage(storageInfo, dir, true)) {
            var saved = region.read(location);
            if (!Arrays.equals(payload, saved.getByteArray("fixture").orElseThrow())) throw new AssertionError("wrong bytes");
        }
        System.out.println("LARGE_REGION_OK bytes=" + payload.length + " external=true");
    }
}
