import cn.hotcoco.cocoheart.storage.LegacyContent;
import cn.hotcoco.cocoheart.storage.LegacyLevel;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;

/** 在临时目录初始化包内的注册表。检查过程不创建世界、不打开存档锁，也不修复文件。 */
public final class ContentCheck {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException();
        var output = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        if (SharedConstants.getCurrentVersion().dataVersion().version() != 5023) {
            throw new IllegalStateException("Expected the 26.3 registry");
        }
        long start = System.nanoTime();
        String outcome;
        try {
            outcome = LegacyLevel.useBackup(Path.of(args[0])) ? "BACKUP" : "CLEAR";
        } catch (LegacyContent.ScanFailure refused) {
            String cause = String.valueOf(refused.getCause().getMessage());
            outcome = cause.startsWith("Missing legacy block definition ") ? "BLOCK"
                    : cause.startsWith("Missing legacy item definition ") ? "ITEM"
                    : cause.startsWith("Missing legacy entity definition ") ? "ENTITY"
                    : cause.startsWith("Missing legacy block entity definition ") ? "BLOCK_ENTITY" : "STORAGE";
        } catch (IOException malformed) {
            outcome = "METADATA";
        }
        output.println("CONTENT_CHECK " + outcome + " " + (System.nanoTime() - start));
    }
}
