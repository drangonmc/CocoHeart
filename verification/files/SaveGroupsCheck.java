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
        System.out.println("ITEM_GROUPS_OK");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
