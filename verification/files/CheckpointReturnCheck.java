package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.items.SaveGroups;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** 暂停第一批，排入八对玩家与仓库。第二批写完时，第三批远处农场仍然卡在磁盘上。 */
public final class CheckpointReturnCheck {
    public static void main(String[] args) throws Exception {
        var entered = new CountDownLatch[]{new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1)};
        var resume = new CountDownLatch[]{new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1)};
        var disk = new AtomicReference<Map<String, SaveGroups.Image<Integer>>>();
        var writes = new AtomicInteger();
        var book = new SaveGroups<Integer>(batch -> {
            int index = writes.getAndIncrement();
            if (index < 3) {
                entered[index].countDown();
                await(resume[index]);
            }
            disk.set(batch);
        }, Integer::sum);
        var done = new CountDownLatch(8);
        var tasks = new ArrayList<FutureTask<String>>();
        book.record(Map.of("first", 1));
        book.record(Map.of("farm", 9));
        try {
            require(!book.warm("first"));
            await(entered[0]);
            for (int lane = 0; lane < 8; ++lane) {
                String player = "player" + lane;
                String chest = "chest" + lane;
                book.record(Map.of(player, 13 + lane, chest, 17 - lane));
                require(!book.warm(chest));
                var task = new FutureTask<>(() -> {
                    var version = book.prepare(player);
                    done.countDown();
                    return version;
                });
                tasks.add(task);
                var thread = Thread.ofPlatform().start(task);
                long stop = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (thread.getState() != Thread.State.WAITING && thread.getState() != Thread.State.BLOCKED) {
                    require(!task.isDone() && System.nanoTime() < stop);
                    Thread.sleep(1);
                }
            }
            resume[0].countDown();
            await(entered[1]);
            require(!book.warm("farm"));
            Thread.sleep(150);
            require(done.getCount() == 8 && disk.get().size() == 1);
            resume[1].countDown();
            await(entered[2]);
            boolean all = done.await(1, TimeUnit.SECONDS);
            System.out.println("CHECKPOINT_RETURN ready=" + (8 - done.getCount()) + "/8 farmBlocked=true");
            require(all && book.prepare("idle") == null);
            var saved = disk.get();
            require(saved.size() == 17 && !saved.containsKey("farm"));
            for (int lane = 0; lane < 8; ++lane) {
                String player = "player" + lane;
                String chest = "chest" + lane;
                String version = tasks.get(lane).get(1, TimeUnit.SECONDS);
                require(version.equals(saved.get(player).version()));
                require(saved.get(player).value() == 13 + lane && saved.get(chest).value() == 17 - lane);
                book.acknowledge(player, version);
                book.acknowledge(chest, book.prepare(chest));
            }
        } finally {
            for (var latch : resume) latch.countDown();
        }
        book.acknowledge("first", book.prepare("first"));
        book.acknowledge("farm", book.prepare("farm"));
        book.finish();
        require(disk.get().isEmpty());
        System.out.println("CHECKPOINT_RETURN_OK pairs=8 clean=true");
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(8, TimeUnit.SECONDS)) throw new IOException("test barrier timeout");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException(ex);
        }
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("checkpoint receipt mismatch");
    }
}
