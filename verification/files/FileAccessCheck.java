package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.storage.SaveFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

public final class FileAccessCheck {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory(Path.of("."), "access-");
        // 有原生 POSIX 时直接测试真实目录。压缩包目录没有可用于 Linux 目录确认的文件通道。
        if (Files.getFileAttributeView(dir, PosixFileAttributeView.class) == null) checkArchive(dir);
        checkLocal(dir);
    }

    private static void checkArchive(Path dir) throws Exception {
        try (var archive = java.nio.file.FileSystems.newFileSystem(dir.resolve("access.zip"),
                java.util.Map.of("create", "true", "enablePosixFileAttributes", "true"))) {
            Path saved = Files.writeString(archive.getPath("/level.dat"), "first");
            var mode = PosixFilePermissions.fromString("rw-r-----");
            Files.setPosixFilePermissions(saved, mode);
            SaveFile.replace(saved, temp -> Files.writeString(temp, "second"));
            require(Files.getPosixFilePermissions(saved).equals(mode) && Files.readString(saved).equals("second"));
            System.out.println("ARCHIVE_ACCESS_OK mode=0640");
        }
    }

    private static void checkLocal(Path dir) throws Exception {
        Path file = Files.writeString(dir.resolve("player.dat"), "one");
        Path old = dir.resolve("player.dat_old");
        var view = Files.getFileAttributeView(file, PosixFileAttributeView.class);
        if (view != null) {
            view.setPermissions(PosixFilePermissions.fromString("rw-r-----"));
            var before = view.readAttributes();
            SaveFile.replace(file, tmp -> Files.writeString(tmp, "one"));
            var after = view.readAttributes();
            require(before.group().equals(after.group()) && before.owner().equals(after.owner())
                    && before.permissions().equals(after.permissions()));
            System.out.println("POSIX_ACCESS_OK");
        } else System.out.println("POSIX_ACCESS_SKIPPED");
        SaveFile.replaceKeepingBackup(file, old, tmp -> Files.writeString(tmp, "two"));
        require(Files.readString(old).equals("one") && !Files.isSameFile(file, old));
        SaveFile.replaceKeepingBackup(file, old, tmp -> Files.writeString(tmp, "three"));
        require(Files.readString(old).equals("two") && Files.readString(file).equals("three"));
        System.out.println("FILE_ACCESS_OK");
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("save file rotation or permission mismatch");
    }
}
