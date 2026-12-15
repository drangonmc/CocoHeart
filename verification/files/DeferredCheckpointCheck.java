package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.items.SaveGroups;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class DeferredCheckpointCheck {
    public static void main(String[] args) throws Exception {
        var first = new CountDownLatch(1);
        var disk = new CountDownLatch(1);
        var writes = new AtomicInteger();
        var file = new AtomicReference<Map<String, SaveGroups.Image<Integer>>>();
        var book = new SaveGroups<Integer>(images -> {
            if (writes.incrementAndGet() == 1) {
                first.countDown();
                try {
                    if (!disk.await(5, TimeUnit.SECONDS)) throw new IOException("blocked");
                } catch (InterruptedException error) {
                    throw new IOException(error);
                }
            }
            file.set(images);
        }, Integer::sum);
        for (int i = 0; i < 8; i++) book.record(Map.of("box" + i, 2, "user" + i, 5));
        book.record(Map.of("unrequested", 9));
        require(!book.warm("box0") && first.await(3, TimeUnit.SECONDS));
        long start = System.nanoTime();
        try {
            for (int i = 1; i < 8; i++) require(!book.warm("box" + i));
            require(book.warm("idle") && book.prepare("idle") == null);
            require(file.get() == null);
            book.record(Map.of("box2", 7, "user2", -1));
        } finally {
            disk.countDown();
        }
        long elapsed = System.nanoTime() - start;
        require(elapsed < TimeUnit.SECONDS.toNanos(1));
        book.finish();
        var result = file.get();
        require(writes.get() == 2 && result.size() == 16 && !result.containsKey("unrequested"));
        require(result.get("box2").value() == 9 && result.get("user2").value() == 4);
        for (var e : result.entrySet()) {
            require(book.warm(e.getKey()));
            require(e.getValue().version().equals(book.prepare(e.getKey())));
            book.acknowledge(e.getKey(), e.getValue().version());
        }
        book.finish();
        require(file.get().isEmpty());
        System.out.println("DEFERRED_OK regions=8 batches=2 registrationNs=" + elapsed);
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("checkpoint ordering");
    }
}
