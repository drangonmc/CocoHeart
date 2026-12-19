package cn.hotcoco.cocoheart.storage;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.zip.GZIPInputStream;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/** 导入旧独立维度前只读主档和必要的备份。不能调用会在原目录恢复或重命名文件的加载入口。 */
public final class LegacyLevel {
    private LegacyLevel() {}

    public static boolean useBackup(Path source) throws IOException {
        CompoundTag data;
        boolean fallback = false;
        try {
            data = read(source.resolve("level.dat"));
        } catch (IOException first) {
            try {
                data = read(source.resolve("level.dat_old"));
                fallback = true;
            } catch (IOException second) {
                second.addSuppressed(first);
                throw new IOException("CocoHeart: legacy import stopped. Cannot read level.dat or level.dat_old in " + source, second);
            }
        }
        // 可读但更新的主档不能回落到旧一代再继续写入。
        int supported = SharedConstants.getCurrentVersion().dataVersion().version();
        if (data.getIntOr("DataVersion", -1) > supported
                || data.getCompoundOrEmpty("Version").getIntOr("Id", -1) > supported) {
            throw new IOException("CocoHeart: legacy import stopped. World version newer than this server: " + source);
        }
        LegacyContent.check(source);
        return fallback;
    }

    private static CompoundTag read(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Not a regular world file");
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
             var input = new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream)))) {
            var root = NbtIo.read(input, NbtAccounter.uncompressedQuota());
            // 读到流尾才能验证压缩文件尾部的长度及校验值。
            if (input.read() != -1) throw new IOException("Extra level data");
            var data = root.getCompound("Data").orElseThrow(() -> new IOException("No world data"));
            if (data.getInt("version").isEmpty()) throw new IOException("Missing world format");
            return data;
        } catch (RuntimeException malformed) {
            throw new IOException("Unreadable world data", malformed);
        }
    }

    public static void selectBackup(Path working) throws IOException {
        // 只改动本次独立工作副本，原始两代文件都要留在原件中。
        Path current = working.resolve("level.dat");
        if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
            Files.move(current, working.resolveSibling("unreadable-level.dat"));
        }
        Files.copy(working.resolve("level.dat_old"), current);
        System.getLogger(LegacyLevel.class.getName()).log(System.Logger.Level.WARNING,
                "CocoHeart: legacy import using level.dat_old in the working copy. Check backup dates.");
    }
}
