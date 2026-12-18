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
        for (boolean staged : new boolean[] {false, true}) transitions(storageInfo, location, original, staged);
        System.out.println("LARGE_REGION_OK bytes=" + payload.length + " external=true");
    }

    private static void transitions(RegionStorageInfo info, ChunkPos pos, CompoundTag large, boolean staged) throws Exception {
        Path dir = Files.createTempDirectory(Path.of("."), "external-switch-");
        Path external = dir.resolve("c.-7.2.mcc");
        var small = new CompoundTag();
        small.putInt("value", 23);
        try (var region = new RegionFileStorage(info, dir, true)) {
            region.write(pos, small);
            region.flush();
            Files.createFile(Files.createDirectory(external).resolve("busy"));
            try {
                put(region, pos, large, staged);
                throw new AssertionError("expected refusal");
            } catch (java.io.IOException expected) {
                if (!small.equals(region.read(pos))) throw new AssertionError("old pointer was lost");
            }
        }
        Files.move(external, dir.resolve("held-by-test"));
        try (var region = new RegionFileStorage(info, dir, true)) {
            if (!small.equals(region.read(pos))) throw new AssertionError("lost original on reopen");
            put(region, pos, large, staged);
        }
        var updated = large.copy();
        updated.putInt("value", 99);
        try (var region = new RegionFileStorage(info, dir, true)) {
            if (!large.equals(region.read(pos))) throw new AssertionError("external retry");
            put(region, pos, updated, staged);
        }
        try (var region = new RegionFileStorage(info, dir, true)) {
            if (!updated.equals(region.read(pos))) throw new AssertionError("external replacement");
            put(region, pos, small, staged);
        }
        try (var region = new RegionFileStorage(info, dir, true)) {
            if (!small.equals(region.read(pos)) || Files.exists(external)) throw new AssertionError("internal replacement");
        }
        System.out.println("EXTERNAL_SWITCH_OK staged=" + staged);
    }

    private static void put(RegionFileStorage region, ChunkPos pos, CompoundTag value, boolean staged) throws Exception {
        if (staged) region.moonrise$finishWrite(pos.x(), pos.z(), region.moonrise$startWrite(pos.x(), pos.z(), value));
        else region.write(pos, value);
        region.flush();
    }
}
