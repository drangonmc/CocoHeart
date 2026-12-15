package cn.hotcoco.cocoheart.network;

/** 使用服务端已经接受的位移。只改变等待顺序，不扩大距离或跳过区块检查。 */
public final class TravelPriority {
    private int x;
    private int z;

    public void sample(double dx, double dz) {
        double squared = dx * dx + dz * dz;
        if (squared < 0.5625 || squared > 64 || !Double.isFinite(squared)) {
            x = z = 0;
            return;
        }
        double scale = 16.0 / Math.sqrt(squared);
        x = (int) Math.round(scale * dx);
        z = (int) Math.round(scale * dz);
    }

    /** 比较器只在队列重建时复制方向，避免在堆内改变既有元素顺序。 */
    public void freeze(TravelPriority sample) {
        x = sample.x;
        z = sample.z;
    }

    public long rank(int dx, int dz) {
        long distance = (long) dx * dx + (long) dz * dz;
        if (distance <= 2) return distance;
        long forward = (long) dx * x + (long) dz * z;
        // 距离越远，距离本身的权重越大。不会让远处前方的区块抢走脚下的机会。
        return 128L + 16L * distance - 3L * forward;
    }
}
