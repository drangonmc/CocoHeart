package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.network.ChunkFeedback;

public final class ChunkFeedbackCheck {
    public static void main(String[] args) {
        var client = new ChunkFeedback();
        long now = 100;
        require(client.allowance(now) == 9 && client.begin(now));
        client.sent(7);
        require(client.allowance(now + 1) == 0);
        client.acknowledged(4, now + 2);
        for (int i = 0; i < 5; ++i) {
            require(client.allowance(now + 3) == 4 && client.begin(now + 3));
            client.sent(4);
        }
        require(client.allowance(now + 4) == 0);
        client.acknowledged(0.5F, now + 5);
        require(client.allowance(now + 6) == 0 && client.allowance(now + 7) == 1);
        client.acknowledged(Float.NaN, now + 8);
        require(client.allowance(now + 9) == 1);
        client.acknowledged(100, now + 10);
        require(client.allowance(now + 11) == 64);
        var other = new ChunkFeedback();
        require(other.allowance(now) == 9);
        long paused = now + 2_100_000_000L;
        require(client.allowance(paused) == 1 && client.begin(paused));
        require(client.allowance(paused + 1) == 0);
        client.acknowledged(3, paused + 100_000_000L);
        require(client.allowance(paused + 100_000_001L) == 3);
        require(other.begin(now) && other.allowance(paused) == 1 && other.begin(paused));
        require(other.allowance(paused + 1) == 0 && !other.begin(paused + 1));
        require(other.allowance(paused + 500_000_000L) == 1 && other.begin(paused + 500_000_000L));
        other.acknowledged(2, paused + 600_000_000L);
        require(other.allowance(paused + 600_000_001L) == 2);
        var late = new ChunkFeedback();
        require(late.begin(now));
        for (int i = 0; i < 4; i++) {
            long moment = paused + i * 250_000_000L;
            require(late.allowance(moment) == 1 && late.begin(moment));
            require(late.allowance(moment + 1) == 0 && !late.begin(moment + 1));
        }
        require(late.allowance(paused + 1_100_000_000L) == 0);
        for (int i = 0; i < 12; i++) {
            long moment = paused + 1_500_000_000L + i;
            late.acknowledged(2, moment);
            require(late.allowance(moment) == 2 && late.begin(moment));
            require(late.allowance(moment) == 0 && !late.begin(moment));
        }
        System.out.println("CHUNK_FEEDBACK_OK slow,fast,timeout,independent");
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("chunk feedback");
    }
}
