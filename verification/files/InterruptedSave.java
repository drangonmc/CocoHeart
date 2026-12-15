package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.storage.SaveFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** 仅结束本测试创建的子进程。父进程检查正式文件，再用同一路径重试。 */
public final class InterruptedSave {
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("child")) {
            Path target = Path.of(".").toAbsolutePath().resolve("record.dat");
            if (!Files.readString(target).equals("confirmed")) {
                throw new AssertionError("unexpected fixture");
            }
            SaveFile.replace(target, tmp -> {
                Files.writeString(tmp, "half");
                Runtime.getRuntime().halt(73);
            });
            throw new AssertionError("interruption not reached");
        }
        Path dir = Files.createTempDirectory(Path.of("."), "stop-mid-write-");
        Path target = Files.writeString(dir.resolve("record.dat"), "confirmed");
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        Process child = new ProcessBuilder(java.toString(), "-cp", System.getProperty("java.class.path"),
                InterruptedSave.class.getName(), "child").directory(dir.toFile()).inheritIO().start();
        if (!child.waitFor(15, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            throw new AssertionError("child hung");
        }
        if (child.exitValue() != 73 || !Files.readString(target).equals("confirmed")) {
            throw new AssertionError("interrupted write replaced old data");
        }
        try (var files = Files.list(dir)) {
            var pending = files.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList();
            if (pending.size() != 1 || !Files.readString(pending.getFirst()).equals("half")) {
                throw new AssertionError("missing partial write");
            }
        }
        Path unrelated = Files.writeString(dir.resolve(".cocoheart-note.tmp"), "keep");
        SaveFile.clearInterrupted(dir);
        try (var files = Files.list(dir)) {
            if (!Files.exists(unrelated) || files.count() != 2) throw new AssertionError("cleanup scope");
        }
        try {
            SaveFile.replace(target, tmp -> {
                Files.writeString(tmp, "incomplete");
                throw new IOException("expected test interruption");
            });
            throw new AssertionError("failure was hidden");
        } catch (IOException expected) {
            if (!Files.readString(target).equals("confirmed")) {
                throw new AssertionError("exception replaced old data");
            }
        }
        SaveFile.replace(target, tmp -> Files.writeString(tmp, "recovered"));
        if (!Files.readString(target).equals("recovered")) {
            throw new AssertionError("retry failed");
        }
        System.out.println("INTERRUPTED_SAVE_OK old_preserved=true retry=true");
    }
}
