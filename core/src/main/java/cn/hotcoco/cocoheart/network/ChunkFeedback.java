package cn.hotcoco.cocoheart.network;

/** 只根据这条连接的批次与回执计数。一个回执只归还一个在途名额。 */
public final class ChunkFeedback {
    private static final int MAX_BATCHES = 5;
    private static final long TIMEOUT = 2_000_000_000L;
    private static final long PROBE_DELAY = 250_000_000L;
    private int pending;
    private long lastProgress;
    private boolean confirmed;
    private long lastProbe;
    private float preferred = 9.0F;
    private float credit;

    private boolean stalled(long now) {
        return pending != 0 && now - lastProgress >= TIMEOUT;
    }

    public int allowance(long now) {
        if (pending >= MAX_BATCHES) return 0;
        if (stalled(now)) return now - lastProbe >= PROBE_DELAY ? 1 : 0;
        if (pending > 0 && !confirmed) return 0;
        credit = Math.min(credit + preferred, Math.max(1.0F, preferred));
        return (int) credit;
    }

    public boolean begin(long now) {
        if (pending >= MAX_BATCHES) return false;
        if (stalled(now)) {
            if (now - lastProbe < PROBE_DELAY) return false;
            lastProbe = now;
        } else if (!confirmed && pending > 0) return false;
        if (pending++ == 0) lastProgress = lastProbe = now;
        return true;
    }

    public void sent(int count) {
        credit = Math.max(0.0F, credit - count);
    }

    public void acknowledged(float desired, long now) {
        if (pending == 0) return;
        if (stalled(now)) credit = 0;
        --pending;
        lastProgress = now;
        confirmed = true;
        preferred = Float.isFinite(desired) ? Math.clamp(desired, 0.01F, 64.0F) : 1.0F;
    }
}
