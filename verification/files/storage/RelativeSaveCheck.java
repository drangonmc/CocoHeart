package cn.hotcoco.cocoheart.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** 文件名不带父路径也应能在同目录原子替换。备份可以放在另一已存在目录。 */
public final class RelativeSaveCheck {
    public static void main(String[] args) throws Exception {
        Path main = Path.of("relative-" + UUID.randomUUID() + ".dat");
        Path backup = main.resolveSibling(main + "_old");
        Path other = Files.createTempDirectory(Path.of("."), "other-backup-").resolve("level.dat_old");
        SaveFile.replace(main, tmp -> Files.writeString(tmp, "first"));
        SaveFile.replaceKeepingBackup(main, backup, tmp -> Files.writeString(tmp, "second"));
        check(main, "second", backup, "first");
        SaveFile.replaceKeepingBackup(main, other, tmp -> Files.writeString(tmp, "third"));
        check(main, "third", other, "second");
        try {
            SaveFile.replaceKeepingBackup(main, other, tmp -> {
                Files.writeString(tmp, "partial");
                throw new IOException("test writer");
            });
            throw new AssertionError("expected write error");
        } catch (IOException expected) {
            if (!"test writer".equals(expected.getMessage())) throw expected;
        }
        check(main, "third", other, "second");
        SaveFile.replaceStatistics(main, tmp -> Files.writeString(tmp, "stats"));
        check(main, "stats", backup, "first");
        System.out.println("RELATIVE_SAVE_OK rotation=true otherDirectory=true failedWriter=true stats=true");
    }

    private static void check(Path file, String wanted, Path backup, String previous) throws Exception {
        if (!Files.readString(file).equals(wanted) || !Files.readString(backup).equals(previous)
                || Files.isSameFile(file, backup)) throw new AssertionError("wrong save or backup");
    }
}
