package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.items.SaveGroups;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** 暂停一次写入，核对远端登记、同一键的新版本、旧回执、迟到回执和失败重试。 */
public final class SaveIsolationCheck {
    public static void main(String[] args) throws Exception {
        inFlight(false);
        inFlight(true);
        pendingChanges();
        queuedGroups();
        competingWrites();
        System.out.println("ISOLATION_OK in-flight,unrelated,late,failed,concurrent");
    }

    private static void inFlight(boolean fail) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var pause = new AtomicBoolean(false);
        var file = new AtomicReference<Map<String, SaveGroups.Image<Integer>>>(Map.of());
        var book = new SaveGroups<Integer>(batch -> {
            if (pause.compareAndSet(true, false)) {
                entered.countDown();
                await(release);
                if (fail) throw new IOException("blocked write");
            }
            file.set(batch);
        }, Integer::sum);
        book.record(Map.of("closed", 1, "late", 2));
        var closed = book.prepare("closed");
        var late = book.prepare("late");
        book.acknowledge("closed", closed);
        book.record(Map.of("west", 7, "chest", 3));
        pause.set(true);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var saving = pool.submit(() -> book.prepare("west"));
            require(entered.await(3, TimeUnit.SECONDS), "missing checkpoint");
            try {
                var independent = pool.submit(() -> {
                    book.record(Map.of("east", 9));
                    book.acknowledge("late", late);
                    book.record(Map.of("chest", 5, "third", 1));
                });
                independent.get(2, TimeUnit.SECONDS);
                require(book.prepare("unrelated") == null, "unrelated save changed");
                require(file.get().get("late").value() == 2, "prior image mutated");
            } finally {
                release.countDown();
            }
            try {
                var version = saving.get(3, TimeUnit.SECONDS);
                require(!fail && version.equals(file.get().get("west").version()), "write incorrectly confirmed");
            } catch (java.util.concurrent.ExecutionException error) {
                require(fail && error.getCause() instanceof IOException, "wrong error");
                require(file.get().containsKey("closed") && !file.get().containsKey("west"), "partial write published");
                book.prepare("west");
            }
        }
        var west = book.prepare("west");
        require(!file.get().containsKey("east"), "unrequested group written");
        if (!fail) require(file.get().get("chest").value() == 3, "future edits leaked into initial file");
        var old = file.get().get("chest").version();
        if (!fail) book.acknowledge("chest", old);
        var latest = book.prepare("chest");
        require(fail || !latest.equals(old), "new edit lost");
        var saved = file.get();
        require(saved.get("chest").value() == 8 && saved.get("third").value() == 1, "new group lost a member");
        require(!saved.containsKey("closed") && !saved.containsKey("late"), "late cleanup dropped");
        book.acknowledge("west", west);
        book.acknowledge("chest", latest);
        book.acknowledge("third", book.prepare("third"));
        book.acknowledge("east", book.prepare("east"));
        book.finish();
        require(file.get().isEmpty(), "stale state");
    }

    // 同一只箱子在写第一版期间重新变化。第一版不能作为第二版的凭据。
    private static void pendingChanges() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var history = new java.util.ArrayList<Map<String, SaveGroups.Image<Integer>>>();
        var book = new SaveGroups<Integer>(batch -> {
            if (history.isEmpty()) {
                entered.countDown();
                await(release);
            }
            history.add(batch);
        }, (old, value) -> value);
        book.record(Map.of("left", 3, "right", 6));
        try (var pool = Executors.newSingleThreadExecutor()) {
            var save = pool.submit(() -> book.prepare("left"));
            require(entered.await(2, TimeUnit.SECONDS), "not writing");
            book.record(Map.of("left", 2, "right", 7));
            release.countDown();
            String version = save.get(3, TimeUnit.SECONDS);
            require(history.size() == 2 && history.getFirst().get("left").value() == 3
                    && history.getLast().get("left").value() == 2 && history.getLast().get("right").value() == 7
                    && version.equals(history.getLast().get("left").version()), "changed key skipped");
        }
    }

    // 暂停首笔写入，直到另外两笔都在等待同一个文件。两笔可以合写，未请求的组不可写。
    private static void queuedGroups() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var history = new java.util.ArrayList<Map<String, SaveGroups.Image<Integer>>>();
        var book = new SaveGroups<Integer>(batch -> {
            if (history.isEmpty()) {
                entered.countDown();
                await(release);
            }
            history.add(batch);
        }, (old, value) -> value);
        for (String key : java.util.List.of("one", "two", "three", "later")) book.record(Map.of(key, 1));
        try (var pool = Executors.newSingleThreadExecutor()) {
            var first = pool.submit(() -> book.prepare("one"));
            require(entered.await(2, TimeUnit.SECONDS), "not writing");
            var a = new java.util.concurrent.FutureTask<>(() -> book.prepare("two"));
            var b = new java.util.concurrent.FutureTask<>(() -> book.prepare("three"));
            Thread t1 = Thread.ofPlatform().start(a);
            Thread t2 = Thread.ofPlatform().start(b);
            long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            try {
                while (t1.getState() != Thread.State.WAITING || t2.getState() != Thread.State.WAITING) {
                    require(System.nanoTime() < stop, "saves not queued");
                    Thread.sleep(1);
                }
            } finally {
                release.countDown();
            }
            require(first.get() != null && a.get() != null && b.get() != null, "missing versions");
            require(history.size() == 2 && history.getFirst().size() == 1
                    && history.getLast().keySet().equals(java.util.Set.of("one", "two", "three")), "unexpected batching");
        }
    }

    private static void competingWrites() throws Exception {
        var writers = new AtomicInteger();
        var file = new AtomicReference<Map<String, SaveGroups.Image<Integer>>>();
        var book = new SaveGroups<Integer>(batch -> {
            require(writers.incrementAndGet() == 1, "parallel writers");
            try {
                file.set(batch);
            } finally {
                writers.decrementAndGet();
            }
        }, (old, value) -> value);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var tasks = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int lane = 0; lane < 8; lane++) {
                String left = "a" + lane;
                String right = "b" + lane;
                tasks.add(pool.submit(() -> {
                    for (int i = 1; i <= 300; i++) {
                        book.record(Map.of(left, i, right, 301 - i));
                        var a = book.prepare(left);
                        var b = book.prepare(right);
                        var snap = file.get();
                        require(snap.get(left).value() + snap.get(right).value() == 301
                                && a.equals(snap.get(left).version()) && b.equals(snap.get(right).version()), "torn pair");
                        book.acknowledge(left, a);
                        book.acknowledge(right, b);
                    }
                    return true;
                }));
            }
            for (var result : tasks) result.get(10, TimeUnit.SECONDS);
        }
        book.finish();
        require(file.get().isEmpty(), "stale concurrent images");
    }

    private static void await(CountDownLatch latch) {
        try {
            require(latch.await(5, TimeUnit.SECONDS), "timeout");
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static void require(boolean condition, String problem) {
        if (!condition) throw new AssertionError(problem);
    }
}
