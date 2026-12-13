package cn.hotcoco.cocoheart.storage;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** 先在同一个目录写完整的新文件，最后一步才替换正式存档。 */
public final class SaveFile {
    private SaveFile() {}

    @FunctionalInterface
    public interface Writer {
        void write(Path temporary) throws IOException;
    }

    public static void replace(Path target, Writer writer) throws IOException {
        Path temporary = Files.createTempFile(target.getParent(), ".cocoheart-", ".tmp");
        try {
            writer.write(temporary);
            try (FileChannel file = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                file.force(true);
            }
            // 文件系统不支持原子替换时，把失败交还调用者，绝不先删掉旧档。
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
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
