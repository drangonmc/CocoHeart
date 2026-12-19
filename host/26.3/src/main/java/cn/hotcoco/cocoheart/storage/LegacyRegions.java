package cn.hotcoco.cocoheart.storage;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;

/** 仅供升级前使用。游戏的 RegionFile 在读取异常时可能重建索引，盘点必须只打开读通道。 */
final class LegacyRegions {
    private static final int SECTOR = 4096;
    private static final Pattern NAME = Pattern.compile("r\\.(-?[0-9]+)\\.(-?[0-9]+)\\.mca");

    private LegacyRegions() {}

    @FunctionalInterface
    interface Reader {
        void inspect(CompoundTag tag, Path file, int index) throws IOException;
    }

    static void inspect(Path directory, Reader reader) throws IOException {
        Set<Path> external = new HashSet<>();
        Set<Path> observed = new HashSet<>();
        try (var files = Files.newDirectoryStream(directory)) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (name.endsWith(".mcc")) {
                    regular(file);
                    observed.add(file);
                } else if (name.endsWith(".mca")) {
                    regular(file);
                    var match = NAME.matcher(name);
                    if (!match.matches()) throw new IOException("Invalid region file name: " + file);
                    int x = Math.multiplyExact(Integer.parseInt(match.group(1)), 32);
                    int z = Math.multiplyExact(Integer.parseInt(match.group(2)), 32);
                    read(file, x, z, reader, external);
                }
            }
        }
        if (!external.equals(observed)) throw new IOException("Unpaired external chunk in " + directory);
    }

    private static void regular(Path file) throws IOException {
        if (!Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isRegularFile()) {
            throw new IOException("Expected a regular file: " + file);
        }
    }

    private static void read(Path file, int minX, int minZ, Reader reader, Set<Path> external) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size < 2 * SECTOR) throw new IOException("Truncated region header: " + file);
            ByteBuffer offsets = bytes(channel, 0, SECTOR);
            var sectors = new BitSet();
            sectors.set(0, 2);
            for (int index = 0; index < 1024; index++) {
                int entry = offsets.getInt();
                if (entry == 0) continue;
                int first = entry >>> 8;
                int length = entry & 255;
                int busy = sectors.nextSetBit(first);
                if (length == 0 || busy >= 0 && busy < first + length) {
                    throw new IOException("Invalid or overlapping chunk sectors: " + file);
                }
                sectors.set(first, first + length);
                long start = (long) first * SECTOR;
                ByteBuffer prefix = bytes(channel, start, 5);
                int encoded = prefix.getInt();
                int flags = Byte.toUnsignedInt(prefix.get());
                var kind = RegionFileVersion.fromId(flags & 127);
                if (encoded < 1 || encoded > length * SECTOR - 4 || start + encoded + 4 > size || kind == null
                        || (flags & 127) < 1 || (flags & 127) > 4) {
                    throw new IOException("Unsupported or truncated chunk stream: " + file);
                }
                int x = minX + (index & 31);
                int z = minZ + (index >>> 5);
                InputStream payload;
                if ((flags & 128) == 0) {
                    payload = new ByteArrayInputStream(bytes(channel, start + 5, encoded - 1).array());
                } else {
                    Path side = file.resolveSibling("c." + x + "." + z + ".mcc");
                    if (encoded != 1 || !external.add(side)) throw new IOException("Invalid external chunk: " + file);
                    regular(side);
                    payload = Files.newInputStream(side, LinkOption.NOFOLLOW_LINKS);
                }
                try (payload; var in = new DataInputStream(new BufferedInputStream(kind.wrap(payload)))) {
                    CompoundTag tag = NbtIo.read(in, NbtAccounter.uncompressedQuota());
                    if (in.read() != -1) throw new IOException("Trailing chunk data: " + file);
                    reader.inspect(tag, file, index);
                }
            }
            if (size != channel.size() || !offsets.rewind().equals(bytes(channel, 0, SECTOR))) {
                throw new IOException("Region changed during content check: " + file);
            }
        }
    }

    private static ByteBuffer bytes(FileChannel channel, long offset, int count) throws IOException {
        var buffer = ByteBuffer.allocate(count);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offset + buffer.position()) <= 0) throw new EOFException("Truncated region file");
        }
        return buffer.flip();
    }
}
