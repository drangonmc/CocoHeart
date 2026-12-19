package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.storage.WorldImport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** 在副本复制第一份文件后结束独立子进程，防止下次开服继续制造半成品。 */
public final class ImportCutCheck {
    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            if (!Files.isRegularFile(Path.of("copy.trial"))) throw new AssertionError("trial only");
            WorldImport.prepare(Path.of("separate"), Path.of("active/target"));
            return;
        }
        Path root = Files.createTempDirectory(Path.of("."), "import-cut-").toRealPath();
        Path active = Files.createDirectory(root.resolve("active"));
        Path source = Files.createDirectory(root.resolve("separate"));
        Files.createFile(root.resolve("copy.trial"));
        Files.writeString(source.resolve("level.dat"), "original");
        for (int i = 0; i < 400; ++i) Files.writeString(source.resolve("extra-" + i), "preserve-" + i);
        // 扩大可观察的复制窗口，避免快速临时盘上一轮调度内就完成全部文件。
        for (int i = 0; i < 16; i++) Files.write(source.resolve("pad-" + i), new byte[524288]);
        var executable = Path.of(System.getProperty("java.home"), "bin", "java");
        var child = new ProcessBuilder(executable.toString(), "-cp", System.getProperty("java.class.path"),
                ImportCutCheck.class.getName(), "copy").directory(root.toFile()).inheritIO().start();
        Path work = null;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        try {
            while (child.isAlive() && System.nanoTime() < end) {
                if (work == null) {
                    try (var children = Files.newDirectoryStream(root, "separate.cocoheart-archive-*")) {
                        for (var archive : children) work = archive.resolve("work");
                    }
                }
                if (work != null && Files.isDirectory(work)) {
                    try (var copies = Files.newDirectoryStream(work)) {
                        if (copies.iterator().hasNext()) break;
                    }
                }
                Thread.sleep(1);
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly();
            if (!child.waitFor(5, TimeUnit.SECONDS)) throw new AssertionError("test child still live");
        }
        if (work == null || child.exitValue() == 0) throw new AssertionError("missed the copy window");
        long copied;
        try (var entries = Files.list(work)) {
            copied = entries.count();
        }
        if (copied == 0 || copied >= 417) throw new AssertionError("not a partial copy");
        for (int i = 0; i < 400; ++i) {
            if (!Files.readString(source.resolve("extra-" + i)).equals("preserve-" + i)) throw new AssertionError("lost source");
        }
        boolean blocked = false;
        try {
            WorldImport.checkLocation(root, source, active, active.resolve("target"));
        } catch (IOException expected) {
            if (!expected.getMessage().contains("unfinished migration")) throw expected;
            blocked = true;
        }
        System.out.println("IMPORT_CUT partial=" + copied + " retained=400 repeatBlocked=" + blocked);
        if (!blocked) throw new AssertionError("interrupted copy accepted again");
    }
}
