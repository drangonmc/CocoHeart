package cn.hotcoco.cocoheart.status;

import java.util.Arrays;
import java.util.Locale;

/** 使用实际采样数和最近秩百分位。没有有效样本时调用者显示未测。 */
record RegionNumbers(int count, double tps, double averageMs, double p95Ms, double p99Ms, double maxMs) {
    static RegionNumbers from(double tps, long[] elapsed) {
        if (elapsed == null || elapsed.length == 0 || !Double.isFinite(tps) || tps < 0) return null;
        long[] sorted = elapsed.clone();
        Arrays.sort(sorted);
        if (sorted[0] < 0) return null;
        double total = 0;
        for (long value : sorted) total += value;
        return new RegionNumbers(sorted.length, tps, total / sorted.length / 1_000_000.0,
                percentile(sorted, 95), percentile(sorted, 99), sorted[sorted.length - 1] / 1_000_000.0);
    }

    private static double percentile(long[] sorted, int percent) {
        int rank = (int)(((long) sorted.length * percent - 1) / 100);
        return sorted[rank] / 1_000_000.0;
    }

    String line(boolean chinese) {
        return String.format(Locale.ROOT, chinese
                ? "每秒 %.1f 刻 · 每刻平均 %.2f 毫秒 · 95%% %.2f · 99%% %.2f · 最长 %.2f（%d 刻）"
                : "%.1f TPS · mean %.2f ms · p95 %.2f · p99 %.2f · max %.2f (%d ticks)",
                tps, averageMs, p95Ms, p99Ms, maxMs, count);
    }
}
