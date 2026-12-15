package cn.hotcoco.cocoheart.storage;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** 只接收已从玩家身上分离的数据。队列满时明确拒绝，由所属地区稍后重试。 */
public final class PlayerWrites {
    private static final ThreadPoolExecutor POOL = new ThreadPoolExecutor(3, 3, 30L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), Thread.ofPlatform().daemon().name("CocoHeart-player-save-", 0).factory());

    static {
        POOL.allowCoreThreadTimeOut(true);
    }

    private PlayerWrites() {}

    public static CompletableFuture<Boolean> submit(Callable<Boolean> task) {
        var result = new CompletableFuture<Boolean>();
        POOL.execute(() -> {
            try {
                result.complete(task.call());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    public static long delay(int failures, int phase) {
        int seconds = Math.min(60, 1 << Math.clamp(failures, 1, 6));
        return TimeUnit.MILLISECONDS.toNanos(1000L * seconds + Math.floorMod(phase, 500));
    }
}
