package cn.hotcoco.cocoheart.storage;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;

/** 旧版独立维度只在副本里转换。原件在迁移成功后整体改名，插件的未知资料也跟着保留。 */
public final class WorldImport {
    private static final String PENDING = ".cocoheart-importing";
    private final Path source;
    private final Path archive;
    private final Path working;
    private final Path destination;

    private WorldImport(Path source, Path archive, Path destination) {
        this.source = source;
        this.archive = archive;
        this.working = archive.resolve("work");
        this.destination = destination;
    }

    private static IOException refuse(String reason, Path path) {
        return new IOException("CocoHeart: legacy import stopped (" + reason + "). Keep all files and review " + path);
    }

    /** 在打开旧世界锁之前拒绝穿过链接或误将正式世界当作导入目录。 */
    public static void checkLocation(Path base, Path source, Path activeWorld, Path destination) throws IOException {
        Path worlds = base.toAbsolutePath().normalize();
        Path root = source.toAbsolutePath().normalize();
        Path active = activeWorld.toAbsolutePath().normalize();
        Path target = destination.toAbsolutePath().normalize();
        if (root.equals(worlds) || !root.startsWith(worlds) || root.startsWith(active) || active.startsWith(root)
                || !target.startsWith(active) || target.equals(active)) throw refuse("overlapping paths", root);
        plainDirectories(worlds, root);
        plainDirectories(worlds, active);
        plainDirectories(active, target);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || (!Files.isRegularFile(root.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(root.resolve("level.dat_old"), LinkOption.NOFOLLOW_LINKS))) {
            throw refuse("missing legacy world metadata", root);
        }
        if (Files.isSameFile(root, active)) throw refuse("world alias", source);
        if (!Files.notExists(root.resolve(PENDING), LinkOption.NOFOLLOW_LINKS)) throw refuse("unfinished migration", root);
        if (!Files.notExists(root.resolve("session.lock"), LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(root.resolve("session.lock"), LinkOption.NOFOLLOW_LINKS)) {
            throw refuse("invalid lock", root);
        }
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
            try (var entries = Files.newDirectoryStream(target)) {
                if (entries.iterator().hasNext()) throw refuse("target already contains data", target);
            }
        }
    }

    private static void plainDirectories(Path base, Path path) throws IOException {
        Path current = base;
        for (Path name : base.relativize(path)) {
            current = current.resolve(name);
            if (Files.notExists(current, LinkOption.NOFOLLOW_LINKS)) return;
            if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)
                    || Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isOther()) {
                throw refuse("linked or invalid folder", current);
            }
        }
    }

    /** 只在主世界和旧维度都已锁定时调用。复制失败不创建完成标记，也不移动原件。 */
    public static WorldImport prepare(Path source, Path destination) throws IOException {
        Path root = source.toAbsolutePath().normalize();
        Path pending = root.resolve(PENDING);
        if (!Files.notExists(pending, LinkOption.NOFOLLOW_LINKS)) throw refuse("unfinished migration", root);
        Path archive = root.resolveSibling(root.getFileName() + ".cocoheart-archive-" + java.util.UUID.randomUUID());
        var copy = new WorldImport(root, archive, destination);
        try {
            copy.walk(false);
            // 复制第一份数据前就写明本次归档位置，防止意外中止后反复创建大副本。
            SaveFile.replace(pending, tmp -> Files.writeString(tmp, archive.getFileName().toString()));
            Files.createDirectory(archive);
            SaveFile.confirmDirectory(archive.getParent());
            copy.walk(true);
            return copy;
        } catch (IOException failure) {
            throw new IOException("CocoHeart: legacy import could not prepare copy. Keep source and " + archive, failure);
        }
    }

    private void walk(boolean copying) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                if (!attributes.isDirectory() || attributes.isOther()) throw refuse("invalid directory", dir);
                if (copying) Files.createDirectory(working.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                if (!attributes.isRegularFile() || attributes.isSymbolicLink() || attributes.isOther()) {
                    throw refuse("non-regular entry", path);
                }
                if (!copying || path.equals(source.resolve("session.lock")) || path.equals(source.resolve(PENDING))) {
                    return FileVisitResult.CONTINUE;
                }
                Path target = working.resolve(source.relativize(path));
                Files.copy(path, target, LinkOption.NOFOLLOW_LINKS);
                if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || Files.mismatch(path, target) != -1) {
                    throw refuse("copy mismatch", path);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public Path working() {
        return working;
    }

    /** 在旧目录的锁关闭后才能改名。目标在本次独有目录内，不复用旧名字。 */
    public Path finish() throws IOException {
        Path original = archive.resolve("original");
        if (!Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(original, LinkOption.NOFOLLOW_LINKS)
                || !archive.getFileName().toString().equals(Files.readString(source.resolve(PENDING)))) {
            throw refuse("incomplete or conflicting import", archive);
        }
        Files.move(source, original, StandardCopyOption.ATOMIC_MOVE);
        SaveFile.confirmDirectory(archive);
        SaveFile.confirmDirectory(archive.getParent());
        Files.delete(original.resolve(PENDING));
        SaveFile.confirmDirectory(original);
        return original;
    }
}
