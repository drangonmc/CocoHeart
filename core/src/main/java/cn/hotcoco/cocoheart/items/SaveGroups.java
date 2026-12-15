package cn.hotcoco.cocoheart.items;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BinaryOperator;
import java.util.function.Predicate;

/**
 * 一次交接把几个存档关联起来。直到它们中的一个准备写入，才把整组需要恢复的内容写到磁盘。
 * 值必须是脱离游戏对象的不可变副本。登记锁内不访问世界、不做文件操作，不能在持有登记锁时等文件锁。
 */
public final class SaveGroups<T> {
    public record Image<T>(String version, T value) {}

    @FunctionalInterface
    public interface Writer<T> {
        void publish(Map<String, Image<T>> images) throws IOException;
    }

    private final Writer<T> writer;
    private final BinaryOperator<T> combine;
    private final Object publication = new Object();
    private final Map<String, Integer> waiting = new HashMap<>();
    private final Map<String, Set<String>> groups = new HashMap<>();
    private final Map<String, Image<T>> pending = new HashMap<>();
    private final Map<String, Image<T>> published = new HashMap<>();
    private final Set<String> completed = new HashSet<>();
    private final Set<String> participating = ConcurrentHashMap.newKeySet();
    private final String session = UUID.randomUUID().toString();
    private long sequence;
    private final Set<String> warming = new HashSet<>();
    private Thread background;

    /** 定时保存可等下一轮再取票。登记不等磁盘，同一批请求共用原来的发布和确认规则。 */
    public boolean warm(String key) {
        if (!participating.contains(key)) return true;
        synchronized (this) {
            if (!needsWrite(key)) return true;
            if (warming.size() >= 4096) return true; // 队列已满，仍走原同步流程。
            if (warming.add(key)) waiting.merge(key, 1, Integer::sum);
            if (background == null) background = Thread.startVirtualThread(this::writeWaiting);
            return false;
        }
    }

    private void writeWaiting() {
        try {
            // 给已经到期的相邻区块一点合并机会，不预先写入尚未要求保存的组。
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
            synchronized (publication) {
                for (;;) {
                    Batch<T> batch;
                    synchronized (this) {
                        if (warming.isEmpty()) return;
                        batch = warming.stream().anyMatch(this::needsWrite) ? capture() : null;
                        for (String key : warming) leaveQueue(key);
                        warming.clear();
                    }
                    if (batch != null) publish(batch);
                }
            }
        } catch (IOException | RuntimeException failure) {
            System.getLogger(SaveGroups.class.getName()).log(System.Logger.Level.ERROR,
                    "CocoHeart: inventory checkpoint not committed, retaining changes for retry", failure);
        } finally {
            synchronized (this) {
                // 失败不确认任何记录。此时刚到的新请求仍会在所属地区重试。
                for (String key : warming) leaveQueue(key);
                warming.clear();
                background = null;
            }
        }
    }

    private void leaveQueue(String key) {
        waiting.compute(key, (unused, count) -> count == 1 ? null : count - 1);
    }

    public SaveGroups(Writer<T> writer, BinaryOperator<T> combine) {
        this.writer = writer;
        this.combine = combine;
    }

    public synchronized String pendingVersion(String key) {
        var image = pending.get(key);
        return image == null ? null : image.version();
    }

    public synchronized T publishedValue(String key, String version) {
        var image = published.get(key);
        if (image == null || !image.version().equals(version)) {
            throw new IllegalStateException("CocoHeart: expired checkpoint " + key);
        }
        return image.value();
    }

    public synchronized boolean hasPending(String key) {
        return pending.containsKey(key);
    }

    public synchronized void record(Map<String, T> edits) {
        if (edits.isEmpty()) return;
        Set<String> group = new HashSet<>(edits.keySet());
        for (String key : edits.keySet()) {
            var previous = groups.get(key);
            if (previous != null) group.addAll(previous);
        }
        var updates = new HashMap<String, Image<T>>();
        for (var edit : edits.entrySet()) {
            String key = edit.getKey();
            var old = pending.get(key);
            T value = old == null ? edit.getValue() : combine.apply(old.value(), edit.getValue());
            updates.put(key, new Image<>(session + "/" + ++sequence, value));
        }
        pending.putAll(updates);
        participating.addAll(updates.keySet());
        for (String member : group) groups.put(member, group);
    }

    /** 在普通存档可见之前完成整组登记，失败时维持原状态，允许重试。 */
    public String prepare(String key) throws IOException {
        return prepare(key, value -> true);
    }

    /** 交接途中可以持久化退路，但还不能确认出发地的空白记录就是最终状态。 */
    public String prepare(String key, Predicate<T> ready) throws IOException {
        if (!participating.contains(key)) return null;
        synchronized (this) {
            // 同组的第一份已经发布，其余成员不需要排在另一区域的文件写入之后。
            if (!needsWrite(key)) return version(key, ready);
            waiting.merge(key, 1, Integer::sum);
        }
        synchronized (publication) {
            try {
                // 同一键在写盘期间又被修改时，必须发布新组，不能用旧版本批准新存档。
                for (;;) {
                    Batch<T> batch;
                    synchronized (this) {
                        if (!needsWrite(key)) return version(key, ready);
                        batch = capture();
                    }
                    publish(batch);
                }
            } finally {
                synchronized (this) {
                    leaveQueue(key);
                }
            }
        }
    }

    // 以下状态操作只在持有 this 时进行。publication 串行替换同一份磁盘文件。
    private boolean needsWrite(String key) {
        return groups.containsKey(key) || completed.contains(key);
    }

    private String version(String key, Predicate<T> ready) {
        var image = pending.get(key);
        if (image != null && image != published.get(key)) {
            throw new IllegalStateException("CocoHeart: inventory changed before checkpoint completed");
        }
        return image != null && ready.test(image.value()) ? image.version() : null;
    }

    private record Batch<T>(Map<String, Image<T>> file, Map<String, Image<T>> added, Set<String> retired) {}

    private Batch<T> capture() {
        // 只合并已经有存档请求的组，不提前发布其他机器的中间状态。
        var added = new HashMap<String, Image<T>>();
        for (String key : waiting.keySet()) {
            var group = groups.get(key);
            if (group != null && !added.containsKey(key)) {
                for (String member : group) added.put(member, pending.get(member));
            }
        }
        var next = new HashMap<>(published);
        next.putAll(added);
        return new Batch<>(Map.copyOf(next), added, Set.copyOf(completed));
    }

    private void publish(Batch<T> batch) throws IOException {
        // 失败不更改确认状态。写盘只持有文件锁，不挡住其他地区登记搬运或确认旧存档。
        writer.publish(batch.file());
        synchronized (this) {
            for (String retired : batch.retired()) {
                completed.remove(retired);
                if (!pending.containsKey(retired)) participating.remove(retired);
            }
            // 不把整张旧表复制回来，写盘期间刚收到的回执要继续生效。
            for (var entry : batch.added().entrySet()) {
                String key = entry.getKey();
                published.put(key, entry.getValue());
                if (pending.get(key) == entry.getValue()) {
                    var group = groups.remove(key);
                    group.remove(key);
                }
            }
        }
    }

    /** 老写入可能在下一次交接之后才返回。只允许它确认自己的那一版。 */
    public synchronized void acknowledge(String key, String version) {
        var image = pending.get(key);
        if (image != null && image.version().equals(version) && image == published.get(key)) {
            pending.remove(key);
            // 磁盘上仍有该版本号，下一次普通保存前必须清理它。
            // 明细已经写入目标文件，无需让内存中的副本陪着这个标记等到下次保存。
            published.remove(key);
            completed.add(key);
        }
    }

    public void finish() throws IOException {
        Thread worker;
        synchronized (this) { worker = background; }
        if (worker != null) {
            try { worker.join(); }
            catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted before inventory checkpoint", stopped);
            }
        }
        synchronized (publication) {
            Batch<T> cleanup;
            synchronized (this) {
                if (completed.isEmpty()) return;
                cleanup = new Batch<>(Map.copyOf(published), Map.of(), Set.copyOf(completed));
            }
            publish(cleanup);
        }
    }
}
