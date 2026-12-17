package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.storage.SaveFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;

/** 只接受由隔离脚本准备的临时文件。测试进程本身不能是 root。 */
public final class LinuxSaveCheck {
    public static void main(String[] args) throws Exception {
        var dir = Path.of(args[0]);
        var user = Files.getOwner(dir);
        if (user.getName().equals("root") || !Files.readString(dir.resolve(".trial")).equals("isolated")) {
            throw new AssertionError("unprivileged fixture required");
        }
        for (String name : new String[]{"level.dat", "player.dat", "cocoheart-items.dat", "other-group.dat"}) {
            Path target = dir.resolve(name);
            Path previous = dir.resolve(name + "_old");
            var old = Files.readAttributes(target, PosixFileAttributes.class);
            if (old.owner().equals(user)) throw new AssertionError("wrong initial owner");
            SaveFile.replaceKeepingBackup(target, previous, tmp -> Files.writeString(tmp, "new"));
            var after = Files.readAttributes(target, PosixFileAttributes.class);
            boolean same = !name.equals("other-group.dat");
            if (!Files.readString(target).equals("new") || !Files.readString(previous).equals("old")
                    || !after.owner().equals(user) || same != old.group().equals(after.group())
                    || !PosixFilePermissions.toString(after.permissions()).equals(same ? "rw-r-----" : "rw----r--")) {
                throw new AssertionError("wrong owner, group, mode or contents for " + name);
            }
        }
        Path readonly = dir.resolve("restored.dat");
        Files.writeString(readonly, "old");
        Files.setPosixFilePermissions(readonly, PosixFilePermissions.fromString("r--r-----"));
        SaveFile.replace(readonly, tmp -> Files.writeString(tmp, "new"));
        if (!Files.readString(readonly).equals("new") || Files.isWritable(readonly)) throw new AssertionError("read-only restore");
        Path link = dir.resolve("previous-link.dat");
        Files.createSymbolicLink(link, readonly.getFileName());
        try {
            SaveFile.replaceKeepingBackup(readonly, link, tmp -> Files.writeString(tmp, "wrong"));
            throw new AssertionError("symlink backup accepted");
        } catch (java.io.IOException expected) {
            if (!Files.isSymbolicLink(link) || !Files.readString(readonly).equals("new")) throw expected;
        }
        SaveFile.confirmDirectory(dir);
        System.out.println("LINUX_DIRECTORY_OK readonly=true backupRejected=true");
        System.out.println("LINUX_SAVE_OK foreignOwner=4 sharedGroup=3 unavailableGroup=1");
    }
}
