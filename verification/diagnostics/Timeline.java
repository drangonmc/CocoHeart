import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

/** 将本机录制转换为不含路径、玩家资料或完整调用栈的结构化时间线。 */
public final class Timeline {
    public static void main(String[] args) throws Exception {
        var rows = new ArrayList<RecordedEvent>();
        try (var file = new RecordingFile(Path.of(args[0]))) {
            while (file.hasMoreEvents()) {
                var event = file.readEvent();
                if (event.getEventType().getName().equals("cocoheart.Interval")
                        || event.getEventType().getName().equals("jdk.GCHeapSummary")
                        || event.getDuration().toNanos() > 0) rows.add(event);
            }
        }
        rows.sort(Comparator.comparing(RecordedEvent::getStartTime));
        for (var event : rows) {
            String type = event.getEventType().getName();
            long nanos = event.getStartTime().getEpochSecond() * 1_000_000_000L + event.getStartTime().getNano();
            long duration = event.getDuration().toNanos();
            if (type.equals("cocoheart.Interval")) {
                System.out.println("gap " + nanos + " " + duration + " " + event.getLong("thread") + " "
                        + event.getInt("round") + " " + event.getInt("site") + " " + event.getLong("region")
                        + " " + event.getBoolean("scan") + " " + event.getLong("gapNs"));
            } else if (type.equals("jdk.GCHeapSummary")) {
                if ("After GC".equals(event.getString("when"))) {
                    System.out.println("heap " + nanos + " " + event.getLong("heapUsed"));
                }
            } else if (type.equals("jdk.GCPhasePause")) {
                System.out.println("gc " + nanos + " " + duration + " -1");
            } else if (event.getThread() != null && event.getStackTrace() != null) {
                boolean handoff = false;
                boolean save = false;
                boolean record = false;
                for (var frame : event.getStackTrace().getFrames()) {
                    if (!frame.isJavaFrame()) continue;
                    var method = frame.getMethod();
                    String name = method.getType().getName();
                    if (name.endsWith(".SaveGroups")) {
                        handoff = true;
                        record |= method.getName().equals("record");
                    }
                    if (name.endsWith(".ChunkHolderManager") && method.getName().equals("autoSave")) save = true;
                }
                if (event.hasField("monitorClass") && event.getClass("monitorClass") != null
                        && event.getClass("monitorClass").getName().endsWith(".SaveGroups")) handoff = true;
                if (!handoff && !save) continue;
                String group = record ? "record" : handoff ? "checkpoint" : "otherSave";
                System.out.println(group + "-" + type.substring(4) + " " + nanos + " " + duration
                        + " " + event.getThread().getJavaThreadId());
            }
        }
    }
}
