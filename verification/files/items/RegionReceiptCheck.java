package cn.hotcoco.cocoheart.items;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;

public final class RegionReceiptCheck {
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        var dir = Files.createTempDirectory(Path.of("."), "region-receipt-");
        var source = new LevelStorageSource(dir, dir.resolve("backups"), null, null);
        try (var storage = source.createAccess("trial")) {
            var transfers = new ItemHandoffs(storage);
            var access = ItemHandoffs.class.getDeclaredField("groups");
            access.setAccessible(true);
            var groups = (SaveGroups<CompoundTag>) access.get(transfers);
            java.lang.reflect.Method prepare;
            try {
                prepare = ItemHandoffs.class.getDeclaredMethod("chunkReceipt", String.class);
            } catch (NoSuchMethodException previousVersion) {
                prepare = ItemHandoffs.class.getDeclaredMethod("prepare", String.class);
            }
            prepare.setAccessible(true);
            var keys = java.util.List.of("b/minecraft:overworld/1/2", "e/minecraft:overworld/1/2");
            groups.record(Map.of(keys.getFirst(), new CompoundTag(), keys.getLast(), new CompoundTag()));
            var file = storage.getLevelPath(LevelResource.ROOT).resolve("cocoheart-items.dat");
            int reused = 0;
            for (var key : keys) {
                var version = groups.prepare(key);
                groups.acknowledge(key, version);
                var before = Files.readAllBytes(file);
                if (version.equals(prepare.invoke(transfers, key)) && Arrays.equals(before, Files.readAllBytes(file))) reused++;
            }
            System.out.println("REGION_RECEIPTS reused=" + reused + "/2");
            if (reused != 2) throw new AssertionError("extra rewrite");
        }
    }
}
