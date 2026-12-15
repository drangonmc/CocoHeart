import cn.hotcoco.cocoheart.items.SaveGroups;
import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** 在独立进程用假数据查明引用何时释放，不能拿来推算全服的常驻内存。 */
public final class SaveProbe {
    public static void main(String[] args) throws Exception {
        var store = new SaveGroups<byte[]>(ignored -> {}, (a, b) -> b);
        var refs = save(store);
        System.gc();
        long retained = live(refs);
        store.finish();
        System.gc();
        long remaining = live(refs);
        Reference.reachabilityFence(store);
        System.out.println("PAYLOADS beforeFinish=" + retained + " afterFinish=" + remaining);
        if (remaining != 0) throw new AssertionError("inconclusive GC control");
        contention();
    }

    private static List<WeakReference<byte[]>> save(SaveGroups<byte[]> store) throws Exception {
        var refs = new ArrayList<WeakReference<byte[]>>();
        var updates = new HashMap<String, byte[]>();
        for (int i = 0; i < 128; i++) {
            var data = new byte[256 * 1024];
            refs.add(new WeakReference<>(data));
            updates.put("chunk" + i, data);
        }
        store.record(updates);
        for (var key : updates.keySet()) store.acknowledge(key, store.prepare(key));
        return refs;
    }

    private static long live(List<WeakReference<byte[]>> entries) {
        return entries.stream().filter(ref -> !ref.refersTo(null)).count();
    }

    private static void contention() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var record = new CountDownLatch(1);
        var store = new SaveGroups<Integer>(ignored -> {
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("writer timeout");
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }, (a, b) -> b);
        store.record(Map.of("west", 7));
        try (var workers = Executors.newFixedThreadPool(2)) {
            var save = workers.submit(() -> store.prepare("west"));
            if (!entered.await(2, TimeUnit.SECONDS)) throw new AssertionError("writer missing");
            var other = workers.submit(() -> {
                store.record(Map.of("east", 10));
                record.countDown();
            });
            boolean parallel;
            try {
                parallel = record.await(400, TimeUnit.MILLISECONDS);
            } finally {
                release.countDown();
            }
            if (save.get() == null) throw new AssertionError("version missing");
            other.get();
            System.out.println("RECORDED_WHILE_WRITING=" + parallel);
        }
    }
}
