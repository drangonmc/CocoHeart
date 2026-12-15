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
 * 值必须是脱离游戏对象的不可变副本。锁内不访问世界，不等待游戏线程。
 */
public final class SaveGroups<T> {
    public record Image<T>(String version, T value) {}

    @FunctionalInterface
    public interface Writer<T> {
        void publish(Map<String, Image<T>> images) throws IOException;
    }

    private final Writer<T> writer;
    private final BinaryOperator<T> combine;
    private final Map<String, Set<String>> groups = new HashMap<>();
    private final Map<String, Image<T>> pending = new HashMap<>();
    private final Map<String, Image<T>> published = new HashMap<>();
    private final Set<String> completed = new HashSet<>();
    private final Set<String> participating = ConcurrentHashMap.newKeySet();
    private final String session = UUID.randomUUID().toString();
    private long sequence;

    public SaveGroups(Writer<T> writer, BinaryOperator<T> combine) {
        this.writer = writer;
        this.combine = combine;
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
        // 未参与交接的区块不应等待其他地区写恢复文件。
        if (!participating.contains(key)) return null;
        return prepareLinked(key, ready);
    }

    private synchronized String prepareLinked(String key, Predicate<T> ready) throws IOException {
        var group = groups.get(key);
        if (group != null || completed.contains(key)) {
            var next = new HashMap<>(published);
            completed.forEach(next::remove);
            if (group != null) {
                for (String member : group) next.put(member, pending.get(member));
            }
            writer.publish(Map.copyOf(next));
            for (String retired : completed) {
                if (!pending.containsKey(retired)) participating.remove(retired);
            }
            published.clear();
            published.putAll(next);
            completed.clear();
            if (group != null) group.forEach(groups::remove);
        }
        var current = pending.get(key);
        return current == null || !ready.test(current.value()) ? null : current.version();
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

    public synchronized void finish() throws IOException {
        if (!completed.isEmpty()) prepareLinked(completed.iterator().next(), value -> true);
    }
}
