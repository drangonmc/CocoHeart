package cn.hotcoco.cocoheart.network;

/** 使用服务端已经接受的位移。只改变等待顺序，不扩大距离或跳过区块检查。 */
public final class TravelPriority {
    private int x;
    private int z;

    public void sample(double dx, double dz) {
        double squared = dx * dx + dz * dz;
        // 这里是已经被移动检查接受的位移，几个输入可能同刻到达。传送由调用方明确重置。
        if (squared < 0.5625 || squared > 1024 || !Double.isFinite(squared)) {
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

    /** 正前方看六个区块。近处多备左右各一列，留出转向空间。方向向量按 16 倍计算。 */
    public boolean onRoute(int dx, int dz) {
        if ((x | z) == 0 || Math.abs(dx) > 6 || Math.abs(dz) > 6) return false;
        int along = dx * x + dz * z;
        int across = Math.abs(dz * x - dx * z);
        boolean ahead = along <= 6 * 16 && across <= 24;
        boolean near = along <= 3 * 16 && across <= 40;
        return along >= -16 && (ahead || near);
    }

    /** 急转弯时不等待穿过下一条区块线。缓慢偏航继续沿用现有队列。 */
    public boolean turnedTo(TravelPriority next) {
        return (next.x | next.z) != 0 && x * next.x + z * next.z < 128;
    }

    /** 第二顺位照顾转弯，包含发送前必须就绪的邻居。 */
    public boolean besideRoute(int dx, int dz) {
        if ((x | z) == 0 || Math.abs(dx) > 7 || Math.abs(dz) > 7) return false;
        int along = dx * x + dz * z;
        return along >= -16 && along <= 5 * 16 && Math.abs(dz * x - dx * z) <= 4 * 16;
    }

    public long rank(int dx, int dz) {
        long distance = (long) dx * dx + (long) dz * dz;
        if (distance <= 2) return distance;
        if (onRoute(dx, dz)) return 8L + distance;
        if (besideRoute(dx, dz)) return 64L + distance;
        long forward = (long) dx * x + (long) dz * z;
        // 距离越远，距离本身的权重越大。不会让远处前方的区块抢走脚下的机会。
        return 128L + 16L * distance - 3L * forward;
    }
}
