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
        require(client.allowance(now + 3_000_000_000L) == Integer.MAX_VALUE);
        require(!client.begin(now + 3_000_000_001L));
        System.out.println("CHUNK_FEEDBACK_OK slow,fast,timeout,independent");
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("chunk feedback");
    }
}
