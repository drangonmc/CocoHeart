package cn.hotcoco.cocoheart.recorder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;

public final class RecorderCheck {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("recorder");
    }

    public static void main(String[] args) throws Exception {
        var window = new RegionWindow();
        window.add(1, null, null);
        window.add(2, new long[0], new long[0]);
        window.add(3, new long[] {-1}, new long[] {900});
        check(window.regions == 3 && window.missing == 3 && window.slowId == -1 && window.longest == -1);
        long[] times = new long[100];
        for (int i = 0; i < times.length; i++) times[i] = times.length - i;
        times[0] = 888;
        window.add(4, times, times);
        window.add(5, new long[] {97, 98, 97}, new long[] {50, 50, 50});
        check(window.interval95 == 95 && window.interval99 == 99 && window.intervalMax == 888 && window.intervalId == 4);
        check(window.p95 == 98 && window.slowId == 5 && window.slowSamples == 3);
        check(window.p99 == 99 && window.longest == 888 && times[0] == 888);

        var root = Files.createTempDirectory(Path.of("."), "recorder-write-");
        var alarms = new CopyOnWriteArrayList<String>();
        var writer = new SampleWriter(root, alarms::add);
        // 故意不启动消费者，稳定填满队列。生产者不能等待写盘。
        for (int i = 0; i < 32; i++) check(writer.offer("sample-" + i));
        check(!writer.offer("lost-1") && !writer.offer("lost-2") && alarms.size() == 1);
        writer.start();
        check(writer.finish("{\"attempted\":34"));
        check(Files.readString(root.resolve("closed.json")).contains("\"dropped\":2"));
        var samples = root.resolve("samples.tsv");
        var existing = Files.readString(samples);
        var lines = existing.lines().toList();
        check(lines.size() == 33 && lines.getLast().startsWith("sample-31\t"));
        check(!writer.offer("late"));
        // 目标已存在应视为写入失败，不能截断，不能报保存成功。
        var denied = new SampleWriter(root, alarms::add);
        denied.start();
        check(!denied.finish("{}") && denied.failed() && alarms.size() == 2);
        check(Files.readString(samples).equals(existing));
        var partial = Files.createTempDirectory(root, "marker-");
        Files.createDirectory(partial.resolve("closed.json"));
        var missing = new SampleWriter(partial, alarms::add);
        missing.start();
        check(missing.offer("one"));
        check(!missing.finish("{\"attempted\":1") && missing.failed() && alarms.size() == 3);
        check(Files.readAllLines(partial.resolve("samples.tsv")).size() == 2);
        System.out.println("RECORDER_CHECK_OK window=true queued=32 dropped=2 collision=true markerFailure=true");
    }
}
