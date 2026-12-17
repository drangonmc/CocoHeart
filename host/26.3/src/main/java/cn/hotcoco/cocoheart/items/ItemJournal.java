package cn.hotcoco.cocoheart.items;

import cn.hotcoco.cocoheart.storage.SaveFile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32C;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;

/** 同一个交接批次只写一次。启动时重放已完整写完的批次，保留旧版整份恢复文件的读取入口。 */
final class ItemJournal implements SaveGroups.Writer<CompoundTag> {
    private static final long MAGIC = 0x434f434f49544d32L; // COCOITM2
    private static final int FRAME = 0x43485232;
    private static final int HEADER = 16;
    private final Path file;
    private final ItemRecovery recovery;
    private long offset;
    private long baseSize;
    private int frames;

    ItemJournal(Path file, ItemRecovery recovery) {
        this.file = file;
        this.recovery = recovery;
    }

    @Override
    public void publish(Map<String, SaveGroups.Image<CompoundTag>> all) throws IOException {
        offset = baseSize = frames = 0;
        recovery.publish(all);
    }

    @Override
    public void publishChanges(Map<String, SaveGroups.Image<CompoundTag>> all,
                               Map<String, SaveGroups.Image<CompoundTag>> changed, Set<String> removed) throws IOException {
        if (all.isEmpty()) {
            publish(all);
            return;
        }
        // 压缩时整体原子替换。出错时旧账仍可重放，不能先截掉旧账再写新账。
        if (offset == 0 || !Files.isWritable(file) || frames >= 256 || (offset > 16L * 1024 * 1024 && offset > baseSize * 3)) {
            // 若替换已发生但目录确认失败，下一次仍需整体重建，不能向旧偏移追加。
            offset = 0;
            byte[] frame = encode(all, Set.of());
            SaveFile.replace(file, temp -> {
                try (var output = new java.io.DataOutputStream(Files.newOutputStream(temp))) {
                    output.writeLong(MAGIC);
                    output.write(frame);
                }
            });
            baseSize = offset = Long.BYTES + frame.length;
            frames = 1;
            return;
        }

        byte[] frame = encode(changed, removed);
        boolean started = false;
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            if (channel.size() != offset) throw new IOException("Inventory journal length changed: " + file);
            try {
                channel.position(offset);
                started = true;
                var buffer = ByteBuffer.wrap(frame);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            } catch (IOException failure) {
                try {
                    channel.truncate(offset);
                    channel.force(true);
                } catch (IOException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        } catch (IOException failure) {
            // 写入、截断、关闭任一步未确认，下一次由完整状态替换。不忽略外部改写。
            if (started) offset = 0;
            throw failure;
        }
        offset += frame.length;
        ++frames;
    }

    private static byte[] encode(Map<String, SaveGroups.Image<CompoundTag>> changed,
                                 Set<String> removed) throws IOException {
        var changes = new CompoundTag();
        var retired = new ListTag();
        for (String key : removed) retired.add(StringTag.valueOf(key));
        changes.put("Removed", retired);
        var records = new ListTag();
        for (var entry : changed.entrySet()) {
            var record = new CompoundTag();
            record.putString("Key", entry.getKey());
            record.putString("Version", entry.getValue().version());
            record.put("Snapshot", entry.getValue().value());
            records.add(record);
        }
        changes.put("Records", records);
        var output = new ByteArrayOutputStream();
        NbtIo.writeCompressed(changes, output);
        byte[] body = output.toByteArray();
        var checksum = new CRC32C();
        checksum.update(body);
        return ByteBuffer.allocate(Math.addExact(HEADER, body.length)).putInt(FRAME).putInt(body.length)
                .putInt(~body.length).putInt((int) checksum.getValue()).put(body).array();
    }

    static CompoundTag read(Path file) throws IOException {
        try (var input = new DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(file)))) {
            if (input.readLong() != MAGIC) return NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            var values = new HashMap<String, CompoundTag>();
            long remaining = Files.size(file) - Long.BYTES;
            int count = 0;
            while (remaining > 0) {
                if (remaining < HEADER) break;
                int signature = input.readInt();
                int length = input.readInt();
                int inverted = input.readInt();
                int expected = input.readInt();
                if (count > 0 && (signature | length | inverted | expected) == 0) {
                    // 已确认的完整批次后面只有零填充。任何非零字节都不能按空白丢弃。
                    for (int value; (value = input.read()) != -1;) {
                        if (value != 0) throw new IOException("Non-zero data after empty journal header " + count);
                    }
                    break;
                }
                if (signature != FRAME || length <= 0 || inverted != ~length) {
                    throw new IOException("Invalid inventory journal header " + count);
                }
                if (remaining - HEADER < length) break;
                byte[] bytes = input.readNBytes(length);
                var checksum = new CRC32C();
                checksum.update(bytes);
                if (bytes.length != length || (int) checksum.getValue() != expected) {
                    throw new IOException("Invalid inventory journal checksum " + count);
                }
                var change = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.unlimitedHeap());
                // 同名存档上一笔已完成、新一笔又加入时，必须先移除旧版本。
                for (var tag : change.getList("Removed").orElseThrow()) values.remove(tag.asString().orElseThrow());
                for (var tag : change.getList("Records").orElseThrow()) {
                    var record = (CompoundTag) tag;
                    values.put(record.getString("Key").orElseThrow(), record);
                }
                remaining -= HEADER + (long) length;
                ++count;
            }
            if (count == 0) throw new IOException("Missing initial inventory checkpoint");
            if (remaining > 0) {
                // 只丢弃未写完的最后一批。完整但校验失败的一批必须报错并保留现场。
                System.getLogger(ItemJournal.class.getName()).log(System.Logger.Level.WARNING,
                        "CocoHeart: incomplete final inventory write, using " + count + " complete batches");
            }
            var recovered = new CompoundTag();
            recovered.putInt("Format", 1);
            var records = new ListTag();
            records.addAll(values.values());
            recovered.put("Records", records);
            return recovered;
        }
    }
}
