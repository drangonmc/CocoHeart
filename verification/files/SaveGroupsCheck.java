package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.items.SaveGroups;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 检查关联边界、写入中断以及迟到的旧写入回执。 */
public final class SaveGroupsCheck {
    public static void main(String[] args) throws IOException {
        var file = new AtomicReference<Map<String, SaveGroups.Image<Integer>>>(Map.of());
        var blocked = new AtomicBoolean(true);
        var groups = new SaveGroups<Integer>(batch -> {
            if (blocked.get()) throw new IOException("synthetic refusal");
            file.set(batch);
        }, (old, current) -> current);
        groups.record(Map.of("other", 4));
        groups.record(Map.of("alice", 0, "chest", 10));
        groups.record(Map.of("bob", 2, "chest", 8));
        try {
            groups.prepare("alice");
            throw new AssertionError("accepted a partial checkpoint");
        } catch (IOException expected) {
            require(file.get().isEmpty(), "old file changed");
        }
        blocked.set(false);
        String a = groups.prepare("alice");
        require(file.get().size() == 3 && file.get().get("bob").value() == 2, "wrong group");
        require(file.get().get("chest").value() == 8 && !file.get().containsKey("other"), "wrong contents");
        String first = groups.prepare("chest");
        groups.record(Map.of("bob", 3, "chest", 7));
        groups.acknowledge("alice", a);
        groups.acknowledge("chest", first);
        String latest = groups.prepare("chest");
        require(!first.equals(latest) && file.get().get("chest").value() == 7, "late write won");
        groups.acknowledge("chest", first);
        require(latest.equals(groups.prepare("chest")), "stale acknowledgement cleared newer record");
        groups.acknowledge("chest", latest);
        groups.acknowledge("bob", groups.prepare("bob"));
        groups.finish();
        require(file.get().isEmpty(), "confirmed records not retired");
        cleanupAndRetry();
        System.out.println("ITEM_GROUPS_OK");
    }

    private static void cleanupAndRetry() throws IOException {
        var blocked = new AtomicBoolean();
        var file = new AtomicReference<Map<String, SaveGroups.Image<Integer>>>();
        var groups = new SaveGroups<Integer>(batch -> {
            if (blocked.get()) throw new IOException("cleanup blocked");
            file.set(batch);
        }, (old, value) -> value);
        groups.record(Map.of("source", 5, "target", 4));
        var first = groups.prepare("source");
        var original = file.get();
        groups.acknowledge("source", "wrong version");
        require(first.equals(groups.prepare("source")), "invalid receipt dropped payload");
        groups.acknowledge("source", first);
        blocked.set(true);
        try {
            groups.prepare("source");
            throw new AssertionError("cleanup bypassed");
        } catch (IOException expected) {
            require(original.equals(file.get()), "old recovery record changed on failure");
        }
        blocked.set(false);
        require(groups.prepare("source") == null, "confirmed key still pending");
        require(file.get().size() == 1 && file.get().get("target").value() == 4, "partner lost");
        groups.record(Map.of("source", 3, "target", 6));
        groups.acknowledge("source", first);
        var next = groups.prepare("target");
        require(file.get().get("source").value() == 3 && file.get().get("target").value() == 6, "key reuse failed");
        groups.acknowledge("target", next);
        groups.acknowledge("source", groups.prepare("source"));
        groups.finish();
        require(file.get().isEmpty(), "cleanup not durable");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
