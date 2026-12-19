package cn.hotcoco.cocoheart.recorder;

import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import java.util.ArrayList;
import java.util.Arrays;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;

/** 只取 Folia 的统计，离开地区列表的读锁后再逐个读。三个最大值可能来自不同地区。 */
final class RegionWindow {
    int regions;
    int missing;
    long p95 = -1;
    long p99 = -1;
    long longest = -1;
    long slowId = -1;
    int slowSamples;
    long interval95 = -1;
    long interval99 = -1;
    long intervalMax = -1;
    long intervalId = -1;

    static RegionWindow capture() {
        if (!Bukkit.isGlobalTickThread()) throw new IllegalStateException("Global region required");
        var window = new RegionWindow();
        for (var world : Bukkit.getWorlds()) {
            var regions = new ArrayList<ThreadedRegion<TickRegionData, TickRegionSectionData>>();
            ((CraftWorld) world).getHandle().regioniser.computeForAllRegions(regions::add);
            for (var region : regions) {
                var data = region.getData();
                var handle = data.getRegionSchedulingHandle();
                var report = handle.getTickReport15s(System.nanoTime());
                boolean measured = handle == data.getRegionSchedulingHandle() && report != null && report.collectedTicks() > 0;
                window.add(region.id, measured ? report.timePerTickData().rawData() : null,
                        measured ? report.tpsData().rawData() : null);
            }
        }
        return window;
    }

    void add(long id, long[] raw, long[] interval) {
        regions++;
        if (raw == null || raw.length == 0 || interval == null || interval.length != raw.length) {
            missing++;
            return;
        }
        long[] times = raw.clone();
        Arrays.sort(times);
        // 锁定版 TickData 的 tpsData.rawData 保存相邻刻的起点差（纳秒），不是 TPS 数值。
        long[] gaps = interval.clone();
        Arrays.sort(gaps);
        if (times[0] < 0 || gaps[0] < 0) {
            missing++;
            return;
        }
        long rank95 = times[(int) ((times.length * 95L - 1) / 100)];
        if (rank95 > p95) {
            p95 = rank95;
            slowId = id;
            slowSamples = times.length;
        }
        p99 = Math.max(p99, times[(int) ((times.length * 99L - 1) / 100)]);
        longest = Math.max(longest, times[times.length - 1]);
        interval95 = Math.max(interval95, gaps[(int) ((gaps.length * 95L - 1) / 100)]);
        interval99 = Math.max(interval99, gaps[(int) ((gaps.length * 99L - 1) / 100)]);
        if (gaps[gaps.length - 1] > intervalMax) {
            intervalMax = gaps[gaps.length - 1];
            intervalId = id;
        }
    }
}
