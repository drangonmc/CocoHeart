package cn.hotcoco.cocoheart.verify;

import com.mojang.serialization.Dynamic;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.level.storage.LevelStorageSource;

/** 对实际 level.dat 写入入口验证新旧两代文件，完全使用测试目录。 */
public final class LevelFileCheck {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        var root = Files.createTempDirectory(Path.of("."), "world-header-");
        var source = new LevelStorageSource(root, root.resolve("backups"), null, null);
        Path world = root.resolve("sample");
        Path primary = world.resolve("level.dat");
        Path backup = world.resolve("level.dat_old");
        try (var access = source.createAccess("sample")) {
            write(access, 10);
            if (read(primary) != 10) {
                throw new AssertionError("first world save missing");
            }
            Files.createDirectory(backup);
            Path keep = Files.createFile(backup.resolve("keep"));
            boolean reported = false;
            try {
                write(access, 20);
            } catch (UncheckedIOException expected) {
                reported = true;
            }
            long leftovers;
            try (var files = Files.list(world)) {
                leftovers = files.filter(p -> !p.equals(primary) && (p.toString().endsWith(".tmp")
                        || p.toString().endsWith(".dat"))).count();
            }
            int retained = read(primary);
            System.out.printf("level rejected=%s previous=%d temporary=%d%n", reported, retained, leftovers);
            Files.delete(keep);
            Files.delete(backup);
            write(access, 30);
            if (read(primary) != 30 || read(backup) != 10 || !reported || retained != 10 || leftovers != 0) {
                throw new AssertionError("world save confirmation mismatch");
            }
        }
        System.out.println("LEVEL_FILE_OK current=30 previous=10");
    }

    private static void write(LevelStorageSource.LevelStorageAccess access, int value) {
        var tag = new CompoundTag();
        tag.putInt("sample", value);
        access.saveLevelData(new Dynamic<>(NbtOps.INSTANCE, tag));
    }

    private static int read(Path file) throws Exception {
        var tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        return tag.getCompoundOrEmpty("Data").getIntOr("sample", -1);
    }
}
