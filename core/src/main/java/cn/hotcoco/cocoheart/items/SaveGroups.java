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
 * 值必须是脱离游戏对象的不可变副本。登记锁内不访问世界、不做文件操作，各地区只等自己的交接确认。
 */
public final class SaveGroups<T> {
    public record Image<T>(String version, T value) {}

    @FunctionalInterface
    public interface Writer<T> {
        void publish(Map<String, Image<T>> images) throws IOException;

        default void publishChanges(Map<String, Image<T>> images, Map<String, Image<T>> added,
                                    Set<String> retired) throws IOException {
            publish(images);
        }
    }

    private final Writer<T> writer;
    private final BinaryOperator<T> combine;
    private boolean publishing;
    private final Map<String, Integer> waiting = new HashMap<>();
    private final Map<String, Set<String>> groups = new HashMap<>();
    private final Map<String, Image<T>> pending = new HashMap<>();
    private final Map<String, Image<T>> published = new HashMap<>();
    private final Map<String, String> completed = new HashMap<>();
    private final Set<String> participating = ConcurrentHashMap.newKeySet();
    private final String session = UUID.randomUUID().toString();
    private long sequence;
    private final Set<String> warming = new HashSet<>();
    private Thread background;
    private long resumeAfterFailure;

    public boolean participates(String key) {
        return participating.contains(key);
    }

    public record Ticket(String key, String required, String stamp) {}

    /** 取票与复制游戏状态在同一地区的同一次保存里完成。票只保留版本号。 */
    public synchronized Ticket ticket(String key, Predicate<T> ready) {
        var image = pending.get(key);
        if (image == null) return new Ticket(key, null, completed.get(key));
        return new Ticket(key, image.version(), ready.test(image.value()) ? image.version() : null);
    }

    /** 覆盖票面版本或更晚的交接已经写入，才允许发布冻结的存档。永远只贴原票面的版本。 */
    public synchronized boolean covered(Ticket ticket) {
        if (ticket.required() == null) return true;
        var saved = published.get(ticket.key());
        String written = saved == null ? completed.get(ticket.key()) : saved.version();
        if (written != null && (written.equals(ticket.required())
                || ordinal(written) > ordinal(ticket.required()))) return true;
        // 对应存档若已写完并清账，则该交接不再需要恢复。更新的手动保存会取消旧票。
        if (!pending.containsKey(ticket.key())) return true;
        warm(ticket.key());
        return false;
    }

    private long ordinal(String version) {
        if (!version.startsWith(session + "/")) throw new IllegalStateException("Foreign item checkpoint");
        return Long.parseLong(version.substring(session.length() + 1));
    }

    /** 定时保存可等下一轮再取票。登记不等磁盘，同一批请求共用原来的发布和确认规则。 */
    public boolean warm(String key) {
        if (!participating.contains(key)) return true;
        synchronized (this) {
            if (!groups.containsKey(key)) return true;
            if (warming.size() >= 4096 || (resumeAfterFailure != 0 && System.nanoTime() - resumeAfterFailure < 0)) return false;
            if (warming.add(key)) waiting.merge(key, 1, Integer::sum);
            if (background == null) background = Thread.startVirtualThread(this::writeWaiting);
            return false;
        }
    }

    private void writeWaiting() {
        try {
            // 给已经到期的相邻区块一点合并机会，不预先写入尚未要求保存的组。
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
            for (;;) {
                Batch<T> batch;
                synchronized (this) {
                    while (publishing) awaitPublication();
                    if (warming.isEmpty()) {
                        background = null;
                        return;
                    }
                    batch = warming.stream().anyMatch(this::needsWrite) ? capture() : null;
                    for (String key : warming) leaveQueue(key);
                    warming.clear();
                    if (batch != null) publishing = true;
                }
                if (batch != null) publish(batch);
            }
        } catch (IOException | RuntimeException failure) {
            synchronized (this) {
                resumeAfterFailure = System.nanoTime() + 2_000_000_000L;
            }
            System.getLogger(SaveGroups.class.getName()).log(System.Logger.Level.ERROR,
                    "CocoHeart: inventory checkpoint not committed, retaining changes for retry", failure);
        } finally {
            synchronized (this) {
                // 失败不确认任何记录。正常退出后，不能误清刚接班的线程收到的新请求。
                if (background == Thread.currentThread()) {
                    for (String key : warming) leaveQueue(key);
                    warming.clear();
                    background = null;
                }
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

    /** 仅用于能把已确认版本原样写入新文件的存档。新交接绝不沿用旧凭据。 */
    public synchronized String confirmedVersion(String key) {
        return pending.containsKey(key) ? null : completed.get(key);
    }

    public synchronized T publishedValue(String key, String version) {
        var image = published.get(key);
        // 已完成的实体档只沿用标记，不再有需要合并的实体快照。
        if (image == null && !pending.containsKey(key)) return null;
        if (image == null || !image.version().equals(version)) {
            throw new IllegalStateException("CocoHeart: expired checkpoint " + key);
        }
        return image.value();
    }

    public synchronized boolean outstanding(String key, Predicate<T> contains) {
        var image = pending.get(key);
        return image != null && contains.test(image.value());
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
        try {
            for (;;) {
                Batch<T> batch;
                synchronized (this) {
                    // 上一批若已带上本次保存，即使另一批正在写盘也可以取走回执。
                    while (publishing && needsWrite(key)) awaitPublication();
                    if (!needsWrite(key)) return version(key, ready);
                    batch = capture();
                    publishing = true;
                }
                publish(batch);
            }
        } finally {
            synchronized (this) {
                leaveQueue(key);
            }
        }
    }

    // 只在 synchronized (this) 中调用。等待时释放登记锁，唤醒后重新核对版本。
    private void awaitPublication() throws IOException {
        try {
            wait();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted waiting for inventory checkpoint", interrupted);
        }
    }

    private boolean needsWrite(String key) {
        return groups.containsKey(key) || completed.containsKey(key);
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
        return new Batch<>(Map.copyOf(next), added, Set.copyOf(completed.keySet()));
    }

    private void publish(Batch<T> batch) throws IOException {
        // 同一时间只准一名写入者。失败也要交还写入权，不能发出错误的回执。
        try {
            writer.publishChanges(batch.file(), batch.added(), batch.retired());
            synchronized (this) {
                confirm(batch);
            }
        } finally {
            synchronized (this) {
                publishing = false;
                notifyAll();
            }
        }
    }

    private void confirm(Batch<T> batch) {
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

    /** 老写入可能在下一次交接之后才返回。只允许它确认自己的那一版。 */
    public synchronized void acknowledge(String key, String version) {
        var image = pending.get(key);
        if (image != null && image.version().equals(version) && image == published.get(key)) {
            pending.remove(key);
            // 磁盘上仍有该版本号。下次普通保存必须带上原回执或先清理旧记录。
            // 明细已经写入目标文件，无需让内存中的副本陪着这个标记等到下次保存。
            published.remove(key);
            completed.put(key, version);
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
        Batch<T> cleanup;
        synchronized (this) {
            while (publishing) awaitPublication();
            if (completed.isEmpty()) return;
            cleanup = new Batch<>(Map.copyOf(published), Map.of(), Set.copyOf(completed.keySet()));
            publishing = true;
        }
        publish(cleanup);
    }
}
