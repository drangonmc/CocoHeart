package cn.hotcoco.cocoheart.storage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.LinkOption;
import java.nio.file.FileSystemException;
import java.nio.file.attribute.PosixFilePermission;
import java.util.HashSet;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

/** 先在同一个目录写完整的新文件，最后一步才替换正式存档。 */
public final class SaveFile {
    private SaveFile() {}

    @FunctionalInterface
    public interface Writer {
        void write(Path temporary) throws IOException;
    }

    /** 只在取得世界独占锁且还没有任何保存任务时调用。不递归，不跟随链接。 */
    public static void clearInterrupted(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try (var paths = Files.newDirectoryStream(directory, ".cocoheart-*.tmp")) {
            for (Path file : paths) {
                String name = file.getFileName().toString();
                if (!name.matches("[.]cocoheart-(?:[0-9]{1,20}|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})[.]tmp")) continue;
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(file);
            }
        }
    }

    private static Path temporary(Path target) throws IOException {
        Path directory = target.toAbsolutePath().getParent();
        if (Files.getFileAttributeView(directory, PosixFileAttributeView.class) == null || !Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
            return Files.createTempFile(directory, ".cocoheart-", ".tmp");
        }
        // 新文件遵守所在目录的组继承及进程掩码。已有存档先私有写入，再恢复原有访问范围。
        return Files.createTempFile(directory, ".cocoheart-", ".tmp",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-rw----")));
    }

    private static void preserveAccess(Path from, Path to) throws IOException {
        var source = Files.getFileAttributeView(from, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (source == null || Files.notExists(from, LinkOption.NOFOLLOW_LINKS)) return;
        var existing = source.readAttributes();
        if (!existing.isRegularFile()) throw new IOException("Not a regular save file: " + from);
        var destination = Files.getFileAttributeView(to, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        var current = destination.readAttributes();
        // 原档可能由备份账号恢复。新文件始终属于运行服务器的账号，不要求转让属主的权限。
        var mode = new HashSet<>(existing.permissions());
        if (!current.group().equals(existing.group())) {
            try {
                destination.setGroup(existing.group());
            } catch (FileSystemException | UnsupportedOperationException denied) {
                // 新组可能完全无关。不能把原组的访问权限直接授给它。
                mode.remove(PosixFilePermission.GROUP_READ);
                mode.remove(PosixFilePermission.GROUP_WRITE);
                mode.remove(PosixFilePermission.GROUP_EXECUTE);
                System.getLogger(SaveFile.class.getName()).log(System.Logger.Level.WARNING,
                        "CocoHeart: cannot retain group for " + from + ". Check backup access.", denied);
            }
        }
        destination.setPermissions(mode);
    }

    public static void replace(Path target, Writer writer) throws IOException {
        replaceKeepingBackup(target, null, writer);
    }

    // 本项目永远整体替换正式文件。给上一代文件增加一个名字即可，不再强制复制并刷盘。
    private static void rotate(Path target, Path backup) throws IOException {
        Path link = backup.resolveSibling(".cocoheart-" + java.util.UUID.randomUUID() + ".tmp");
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                || (!Files.notExists(backup, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("Expected regular save files");
        }
        try {
            Files.createLink(link, target);
        } catch (UnsupportedOperationException | IOException unsupported) {
            try {
                replace(backup, tmp -> Files.copy(target, tmp, StandardCopyOption.REPLACE_EXISTING));
            } catch (IOException failure) {
                failure.addSuppressed(unsupported);
                throw failure;
            }
            return;
        }
        try {
            Files.move(link, backup, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            // 两个名称原本就关联同一文件时，部分系统将 move 视为空操作。
            Files.deleteIfExists(link);
        }
    }

    /** Linux 上，文件内容确认与目录中名字的确认是两件事。 */
    public static void confirmDirectory(Path directory) throws IOException {
        if (!"Linux".equals(System.getProperty("os.name"))) return;
        try (var parent = FileChannel.open(directory, StandardOpenOption.READ)) {
            parent.force(true);
        }
    }

    /** 正式档始终保留在原位。旧档轮换失败时仍能用原文件重试。 */
    public static void replaceKeepingBackup(Path target, Path backup, Writer writer) throws IOException {
        publish(target, backup, writer, true);
    }

    /** 统计沿用原游戏的普通写入和关闭语义。玩家档、世界和交接账本仍必须强制确认。 */
    public static void replaceStatistics(Path target, Writer writer) throws IOException {
        publish(target, null, writer, false);
    }

    private static void publish(Path target, Path backup, Writer writer, boolean durable) throws IOException {
        // 断开的链接也占有这个名字。把它视为“新档”会在写完后直接覆盖链接本身。
        if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a regular save file, refusing to replace a link or special file: " + target);
        }
        Path temporary = temporary(target);
        try {
            writer.write(temporary);
            if (durable) {
                try (FileChannel file = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                    file.force(true);
                }
            }
            // 部分文件系统在关闭写入通道时才提交属性。此时再恢复原文件的访问范围。
            preserveAccess(target, temporary);
            if (backup != null && !Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Expected a regular save file: " + target);
                }
                rotate(target, backup);
                // 跨目录轮换时，确认主档目录并不能确认另一处刚发布的备份名称。
                Path backupDir = backup.toAbsolutePath().getParent();
                if (!backupDir.equals(target.toAbsolutePath().getParent())) confirmDirectory(backupDir);
            }
            // 文件系统不支持原子替换时，把失败交还调用者，绝不先删掉旧档。
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (durable) confirmDirectory(target.toAbsolutePath().getParent());
        } catch (IOException | RuntimeException | Error failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }
}
