package cn.hotcoco.cocoheart.verify;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.ReadableByteChannel;
import java.nio.channels.WritableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 仅在临时文件上替换通道。模拟目录头先持久化而尚未确认的数据被丢弃，不声称模拟了物理断电。 */
public final class RegionOrderCheck {
    private static final ChunkPos POS = new ChunkPos(0, 0);
    private static final RegionStorageInfo INFO = new RegionStorageInfo("trial", null, "coco_order");
    private static final int OLD = 713;
    private static final int NEW = 819;

    private static RegionFile open(Path file) throws IOException {
        return new RegionFile(INFO, file, file.getParent(), false);
    }

    private static void save(RegionFile region, int value) throws IOException {
        try (var out = region.getChunkDataOutputStream(POS)) {
            out.writeInt(value);
        }
    }

    private static int load(RegionFile region) throws IOException {
        try (var in = region.getChunkDataInputStream(POS)) {
            return in == null ? -1 : in.readInt();
        }
    }

    private static Path seed() throws Exception {
        Path file = Files.createTempDirectory(Path.of("."), "region-order-").resolve("r.0.0.mca");
        try (var region = open(file)) {
            save(region, OLD);
            region.flush();
        }
        return file;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class Probe extends FileChannel {
        private final FileChannel actual;
        private final Path path;
        private final String failure;
        private final StringBuilder operations = new StringBuilder();
        private byte[] durable;
        private byte[] afterHeader;
        private boolean injected;

        Probe(RegionFile region, Path path, String failure) throws Exception {
            this.path = path;
            this.failure = failure;
            this.durable = Files.readAllBytes(path);
            var slot = RegionFile.class.getDeclaredField("file");
            slot.setAccessible(true);
            actual = (FileChannel) slot.get(region);
            slot.set(region, this);
        }

        @Override public int write(ByteBuffer data, long position) throws IOException {
            int length = actual.write(data, position);
            if (position == 0) {
                operations.append('H');
                if (afterHeader == null) {
                    byte[] current = Files.readAllBytes(path);
                    afterHeader = Arrays.copyOf(durable, Math.max(durable.length, current.length));
                    System.arraycopy(current, 0, afterHeader, 0, 8192);
                }
                fail("header");
            } else if (position >= 8192) {
                operations.append('D');
            }
            return length;
        }

        @Override public void force(boolean metadata) throws IOException {
            require(metadata, "file extension must be included");
            operations.append('F');
            fail(afterHeader == null ? "data-force" : "header-force");
            actual.force(true);
            durable = Files.readAllBytes(path);
        }

        private void fail(String step) throws IOException {
            if (!injected && failure.equals(step)) {
                injected = true;
                throw new IOException("injected " + step);
            }
        }

        @Override protected void implCloseChannel() throws IOException { actual.close(); }
        @Override public int read(ByteBuffer dst, long position) throws IOException { return actual.read(dst, position); }
        @Override public long size() throws IOException { return actual.size(); }
        @Override public long position() throws IOException { return actual.position(); }
        @Override public FileChannel position(long p) throws IOException { actual.position(p); return this; }
        @Override public int read(ByteBuffer dst) throws IOException { return actual.read(dst); }
        @Override public int write(ByteBuffer src) throws IOException { return actual.write(src); }
        @Override public long read(ByteBuffer[] b, int off, int len) throws IOException { return actual.read(b, off, len); }
        @Override public long write(ByteBuffer[] b, int off, int len) throws IOException { return actual.write(b, off, len); }
        @Override public FileChannel truncate(long n) throws IOException { actual.truncate(n); return this; }
        @Override public long transferTo(long p, long n, WritableByteChannel out) throws IOException { return actual.transferTo(p, n, out); }
        @Override public long transferFrom(ReadableByteChannel in, long p, long n) throws IOException { return actual.transferFrom(in, p, n); }
        @Override public MappedByteBuffer map(MapMode m, long p, long n) throws IOException { return actual.map(m, p, n); }
        @Override public FileLock lock(long p, long n, boolean shared) throws IOException { return actual.lock(p, n, shared); }
        @Override public FileLock tryLock(long p, long n, boolean shared) throws IOException { return actual.tryLock(p, n, shared); }
    }

    private static int reopenCopy(byte[] image) throws Exception {
        Path copy = Files.createTempDirectory(Path.of("."), "region-image-").resolve("r.0.0.mca");
        Files.write(copy, image);
        try (var region = open(copy)) {
            return load(region);
        }
    }

    private static void exercise(String failure, boolean clear) throws Exception {
        Path path = seed();
        try (var region = open(path)) {
            require(load(region) == OLD, "bad seed");
            Probe monitor = new Probe(region, path, failure);
            try {
                if (clear) region.clear(POS);
                else save(region, NEW);
                require(failure.isEmpty(), "did not reach " + failure);
            } catch (IOException error) {
                require(monitor.injected && error.getMessage().equals("injected " + failure), "unexpected failure");
            }
            String order = monitor.operations.toString();
            int expected = failure.isEmpty() ? (clear ? -1 : NEW) : OLD;
            int reopened = reopenCopy(monitor.durable);
            int atHeader = monitor.afterHeader == null ? OLD : reopenCopy(monitor.afterHeader);
            System.out.println("REGION_ORDER clear=" + clear + " fault=" + (failure.isEmpty() ? "none" : failure)
                    + " sequence=" + order + " atHeader=" + atHeader + " durable=" + reopened);
            require(monitor.afterHeader == null || atHeader == (clear ? -1 : NEW), "published pointer can precede data");
            require(reopened == expected && load(region) == expected, "disk or in-memory pointer mismatch");
            String normal = clear ? "HF" : "DFHF";
            String wanted = switch (failure) {
                case "data-force" -> "DF";
                case "header" -> normal.substring(0, normal.length() - 1) + "HF";
                case "header-force" -> normal + "HF";
                default -> normal;
            };
            require(order.equals(wanted), "expected " + wanted + " got " + order);
            if (!failure.isEmpty()) {
                save(region, NEW);
                require(load(region) == NEW, "retry failed");
            }
        }
        try (var region = open(path)) {
            require(load(region) == (clear && failure.isEmpty() ? -1 : NEW), "reopen after retry");
        }
    }

    private static void synchronous(boolean clear, boolean fail) throws Exception {
        Path path = seed();
        int expected = fail ? OLD : clear ? -1 : NEW;
        try (var region = new RegionFile(INFO, path, path.getParent(), true)) {
            var monitor = new Probe(region, path, fail ? "header" : "");
            try {
                if (clear) region.clear(POS);
                else save(region, NEW);
                require(!fail, "missed header injection");
            } catch (IOException error) {
                require(monitor.injected && error.getMessage().equals("injected header"), "unexpected IO failure");
            }
            require(reopenCopy(Files.readAllBytes(path)) == expected && load(region) == expected,
                    "sync channel readback before close");
            require(monitor.operations.toString().equals((clear ? "H" : "DH") + (fail ? "HF" : "")),
                    "sync channel order");
            System.out.println("REGION_SYNC clear=" + clear + " headerFault=" + fail + " reopened=" + expected);
        }
        try (var region = open(path)) {
            require(load(region) == expected, "sync channel reopen");
        }
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        for (String failure : new String[]{"", "data-force", "header", "header-force"}) {
            exercise(failure, false);
            if (!failure.equals("data-force")) exercise(failure, true);
        }
        for (boolean clear : new boolean[]{false, true}) {
            synchronous(clear, false);
            synchronous(clear, true);
        }
        System.out.println("REGION_ORDER_OK cases=11");
    }
}
