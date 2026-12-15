package cn.hotcoco.cocoheart.items;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.nbt.CompoundTag;

/** 只挡住写入者。区块所属地区在等待期间继续搬运，旧快照不能替新搬运销账。 */
public final class FrozenRegionCheck {
    public static void main(String[] args) throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var count = new AtomicInteger();
        var book = new SaveGroups<CompoundTag>(batch -> {
            if (count.getAndIncrement() == 0) {
                started.countDown();
                try {
                    if (!release.await(6, TimeUnit.SECONDS)) throw new IOException("test timeout");
                } catch (InterruptedException ex) {
                    throw new IOException(ex);
                }
            }
        }, (a, b) -> b);
        book.record(pair(1));
        var cut = new AutomaticSave(book, book.ticket("b", t -> true), book.ticket("e", t -> true));
        var saved = new AtomicInteger();
        cut.holdTerrain(saved::incrementAndGet);
        cut.holdEntities(saved::incrementAndGet);
        try {
            require(started.await(2, TimeUnit.SECONDS));
            for (int i = 2; i <= 8; i++) {
                Thread.sleep(40);
                book.record(pair(i));
                require(!cut.ready() && saved.get() == 0);
            }
        } finally {
            release.countDown();
        }
        book.finish();
        require(cut.ready());
        cut.release();
        require(saved.get() == 2);
        book.acknowledge("b", cut.blockStamp());
        book.acknowledge("e", cut.stampEntities(0, 0, new CompoundTag()).getStringOr(ItemHandoffs.STAMP, ""));
        for (String key : new String[]{"b", "e"}) {
            require(book.hasPending(key));
            String now = book.prepare(key);
            require(book.publishedValue(key, now).getIntOr("step", 0) == 8);
            book.acknowledge(key, now);
            var next = book.ticket(key, t -> true);
            require(book.covered(next) && now.equals(next.stamp()));
        }
        book.finish();
        System.out.println("FROZEN_REGION_OK heldMs=280 changing=7 staleRejected=true");
    }

    private static Map<String, CompoundTag> pair(int value) {
        var tag = new CompoundTag();
        tag.putInt("step", value);
        return Map.of("b", tag, "e", tag);
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("wrong checkpoint state");
    }
}
