package cn.hotcoco.cocoheart.network;

/** 只根据本条连接的实际地形回执限制在途量。游戏自己的发送速率仍是硬上限。 */
public final class ChunkFeedback {
    private static final int MAX_BATCHES = 5;
    private static final long TIMEOUT = 2_000_000_000L;
    private int pending;
    private long lastProgress;
    private boolean confirmed;
    private boolean stalled;
    private long lastProbe;
    private float preferred = 9.0F;
    private float credit;

    public int allowance(long now) {
        if (pending > 0 && now - lastProgress >= TIMEOUT) {
            // 已回过执的连接只发少量探测。未回过执的代理仍能逐步看到地形。
            if (!stalled) lastProbe = now - 250_000_000L;
            stalled = true;
            if (now - lastProbe >= 250_000_000L) return 1;
            return confirmed ? 0 : 4;
        }
        if (pending >= (confirmed ? MAX_BATCHES : 1)) return 0;
        credit = Math.min(credit + preferred, Math.max(1.0F, preferred));
        return (int) credit;
    }

    public boolean begin(long now) {
        if (stalled) {
            if (now - lastProbe < 250_000_000L) return false;
            lastProbe = now;
            return true;
        }
        if (pending++ == 0) lastProgress = now;
        return true;
    }

    public void sent(int count) {
        credit = Math.max(0.0F, credit - count);
    }

    public void acknowledged(float desired, long now) {
        if (pending == 0) return;
        if (stalled) {
            stalled = false;
            credit = 0;
            pending = 0;
        } else {
            --pending;
        }
        lastProgress = now;
        confirmed = true;
        preferred = Float.isFinite(desired) ? Math.clamp(desired, 0.01F, 64.0F) : 1.0F;
    }
}
