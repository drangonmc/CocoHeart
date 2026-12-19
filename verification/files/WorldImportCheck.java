package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.storage.WorldImport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 只使用本次创建的文件。中断后不自动覆盖任一方，成功后不删除插件原件。 */
public final class WorldImportCheck {
    private static void require(boolean value) {
        if (!value) throw new AssertionError("world import protection");
    }

    private static Path world(Path base, String name) throws IOException {
        Path source = Files.createDirectory(base.resolve(name));
        Files.writeString(source.resolve("level.dat"), "original");
        Files.writeString(Files.createDirectories(source.resolve("插件/子目录")).resolve("items.dat"), "seven");
        Files.writeString(source.resolve("session.lock"), "held");
        return source;
    }

    private static void refuse(Path base, Path source, Path active, Path target) throws IOException {
        try {
            WorldImport.checkLocation(base, source, active, target);
            throw new AssertionError("unsafe import accepted");
        } catch (IOException expected) {
            require(expected.getMessage().contains("legacy import"));
        }
    }

    public static void main(String[] args) throws Exception {
        Path base = Files.createTempDirectory(Path.of("."), "legacy-world-").toRealPath();
        Path active = Files.createDirectory(base.resolve("main"));
        Path target = active.resolve("dimensions/minecraft/the_nether");
        Path source = world(base, "main_nether");
        Path item = Path.of("插件/子目录/items.dat");
        refuse(base, active, active, target);
        refuse(base, source, active, source.resolve("nested"));
        refuse(base, Files.createDirectory(base.resolve("plugin-only")), active, target);
        WorldImport.checkLocation(base, source, active, target);
        var copy = WorldImport.prepare(source, target);
        require(Files.notExists(copy.working().resolve("session.lock")));
        require(!Files.isSameFile(copy.working().resolve(item), source.resolve(item)));
        Files.writeString(copy.working().resolve(item), "changed");
        require(Files.readString(source.resolve(item)).equals("seven"));
        refuse(base, source, active, target);
        try {
            copy.finish();
            throw new AssertionError("missing destination accepted");
        } catch (IOException expected) {
            require(Files.exists(source.resolve(item)));
        }
        Files.createDirectories(target);
        var held = copy.finish();
        require(Files.notExists(source) && Files.notExists(held.resolve(".cocoheart-importing")));
        require(Files.readString(held.resolve(item)).equals("seven"));
        require(Files.readString(held.resolve("level.dat")).equals("original"));
        Path second = world(base, "second");
        Files.writeString(target.resolve("keep.bin"), "active");
        refuse(base, second, active, target);
        require(Files.readString(target.resolve("keep.bin")).equals("active"));
        Path linked = world(base, "linked");
        Path absent = base.resolve("absent");
        boolean checked = false;
        try {
            Files.createSymbolicLink(linked.resolve("broken"), absent);
            checked = true;
        } catch (IOException | UnsupportedOperationException unsupported) {
            System.out.println("IMPORT_LINK_SKIPPED " + unsupported.getClass().getSimpleName());
        }
        if (checked) {
            try {
                WorldImport.prepare(linked, active.resolve("other"));
                throw new AssertionError("link followed");
            } catch (IOException expected) {
                require(Files.isSymbolicLink(linked.resolve("broken")) && Files.notExists(absent));
                require(Files.notExists(linked.resolve(".cocoheart-importing")));
            }
        }
        System.out.println("WORLD_IMPORT_OK collision=true interrupted=true archive=true links=" + checked);
    }
}
