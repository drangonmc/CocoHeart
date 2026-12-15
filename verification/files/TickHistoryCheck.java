package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.common.time.TickData;
import ca.spottedleaf.common.time.TickTime;
import java.util.concurrent.TimeUnit;

/** 使用锁定的运行时库喂入模拟时间戳，不调整系统时间或真实服务器时钟。 */
public final class TickHistoryCheck {
    public static void main(String[] args) {
        long interval = TimeUnit.MILLISECONDS.toNanos(50);
        var history = new TickData(TimeUnit.MINUTES.toNanos(15));
        for (long step = 1; step <= 72_000; step++) {
            long tick = step * interval;
            history.addDataFrom(new TickTime(tick - interval, tick, tick, 0, tick + 500_000, 0, 0, 0, false));
            if (step % 6000 == 0) {
                var report = history.generateTickReport(null, tick + 500_000, interval);
                long count = report.collectedTicks();
                if (count < Math.min(18_000L, step) || count > Math.min(18_001L, step)) {
                    throw new AssertionError("unexpected sample count " + count);
                }
                if (step >= 24_000 && report.collectedTickIntervalStart() < tick - 18_001L * interval) {
                    throw new AssertionError("expired ticks survived");
                }
                System.out.println("TICK_WINDOW minutes=" + step / 1200 + " entries=" + count);
            }
        }
    }
}
