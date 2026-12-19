package cn.hotcoco.cocoheart.recorder;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 单生产者。队列写满时标记漏采，永远不让地区等磁盘。只有关停才等待写完。 */
final class SampleWriter {
    static final String HEADER = "run\tpid\tjvmStartMs\tseq\twallMs\telapsedMs\tphase\tonline\tjoins\tquits\tkicks"
            + "\tteleports\topens\tregions\tmissing\tslowId\tslowSamples\tp95Ns\tp99Ns\tmaxNs\tinterval95Ns\tinterval99Ns\tintervalMaxNs\tintervalId\tscanNs"
            + "\tqueueMs\theapBytes\theapLimit\tdirectBytes\tthreads\topenFiles\tcpuNs\tgcCount\tgcMs\n";
    private record Entry(String text, long stamp) {}
    private final ArrayBlockingQueue<Entry> queue = new ArrayBlockingQueue<>(32);
    private final Path directory;
    private final Consumer<String> alarm;
    private final Thread worker;
    private long dropped;
    private volatile String end;
    private volatile boolean failed;

    SampleWriter(Path directory, Consumer<String> alarm) {
        this.directory = directory;
        this.alarm = alarm;
        worker = Thread.ofPlatform().daemon().name("CocoHeart-record").unstarted(this::write);
    }

    void start() {
        worker.start();
    }

    boolean offer(String sample) {
        if (end != null || failed) return false;
        if (!queue.offer(new Entry(sample, System.nanoTime()))) {
            if (++dropped == 1) alarm.accept("记录队列已满，出现漏采。");
            return false;
        }
        return true;
    }

    boolean failed() {
        return failed;
    }

    boolean finish(String summary) {
        end = summary + ",\"dropped\":" + dropped + "}\n";
        try {
            worker.join(5000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
        return !worker.isAlive() && !failed;
    }

    private static FileChannel create(Path path) throws IOException {
        return FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    }

    private static void append(FileChannel file, String value) throws IOException {
        ByteBuffer buffer = StandardCharsets.US_ASCII.encode(value);
        while (buffer.hasRemaining()) file.write(buffer);
        file.force(true);
    }

    private void write() {
        try {
            try (var file = create(directory.resolve("samples.tsv"))) {
                append(file, HEADER);
                while (end == null || !queue.isEmpty()) {
                    Entry entry = queue.poll(250, TimeUnit.MILLISECONDS);
                    if (entry == null) continue;
                    long delay = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - entry.stamp());
                    append(file, entry.text() + "\t" + delay + Machine.readings() + "\n");
                }
            }
            try (var marker = create(directory.resolve("closed.json"))) {
                append(marker, end);
            }
        } catch (IOException | RuntimeException | InterruptedException error) {
            failed = true;
            alarm.accept("无法完整写入长跑记录，保留已有文件。错误类型 " + error.getClass().getSimpleName());
        }
    }
}
