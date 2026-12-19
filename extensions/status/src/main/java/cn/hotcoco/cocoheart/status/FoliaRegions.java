package cn.hotcoco.cocoheart.status;

import io.papermc.paper.threadedregions.ThreadedRegionizer.ThreadedRegion;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.TickRegions.TickRegionData;
import io.papermc.paper.threadedregions.TickRegions.TickRegionSectionData;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;

/** 只有这里依赖 26.3 的地区指标。读取 Folia 自带的十五秒统计，不遍历玩家、实体或区块内容。 */
final class FoliaRegions {
    private FoliaRegions() {}

    private record Sample(String world, ThreadedRegion<TickRegionData, TickRegionSectionData> region,
                          RegionNumbers numbers) {}

    static RegionNumbers local() {
        var region = TickRegionScheduler.getCurrentRegion();
        return region == null ? null : numbers(region, System.nanoTime());
    }

    private static RegionNumbers numbers(ThreadedRegion<TickRegionData, TickRegionSectionData> region, long now) {
        var handle = region.getData().getRegionSchedulingHandle();
        var report = handle.getTickReport15s(now);
        if (report == null || report.collectedTicks() < 1 || handle != region.getData().getRegionSchedulingHandle()) return null;
        return RegionNumbers.from(report.tpsData().segmentAll().average(), report.timePerTickData().rawData());
    }

    static List<String> report(int limit, boolean chinese) {
        if (!Bukkit.isGlobalTickThread()) throw new IllegalStateException("Expected global scheduler");
        var samples = new ArrayList<Sample>();
        int unavailable = 0;
        for (var world : Bukkit.getWorlds()) {
            String key = world.getKey().asString();
            var regions = new ArrayList<ThreadedRegion<TickRegionData, TickRegionSectionData>>();
            ((CraftWorld) world).getHandle().regioniser.computeForAllRegions(regions::add);
            // 离开地区列表的读锁后再计算，已经变化的地区单列，不填满速。
            long now = System.nanoTime();
            for (var region : regions) {
                var metrics = numbers(region, now);
                if (metrics == null) unavailable++;
                else samples.add(new Sample(key, region, metrics));
            }
        }
        samples.sort(Comparator.<Sample>comparingDouble(s -> s.numbers.p95Ms())
                .thenComparingDouble(s -> s.numbers.maxMs()).reversed());
        var result = new ArrayList<String>();
        for (var sample : samples) {
            if (result.size() == limit) break;
            var center = sample.region.getCenterChunk();
            if (center == null) {
                unavailable++;
                continue;
            }
            var stats = sample.region.getData().getRegionStats();
            String where = sample.world + " #" + sample.region.id + (chinese ? " 中心区块 " : " center chunk ")
                    + center.x() + ", " + center.z();
            String amount = chinese ? " · " + stats.getPlayerCount() + " 人，" + stats.getEntityCount()
                    + " 个实体，" + stats.getChunkCount() + " 个区块" : " · " + stats.getPlayerCount()
                    + " players, " + stats.getEntityCount() + " entities, " + stats.getChunkCount() + " chunks";
            result.add(where + amount + " · " + sample.numbers.line(chinese));
        }
        result.addFirst(chinese ? "最近 15 秒，按每刻耗时的 95% 分位从高到低。列出 " + result.size()
                + " 处，未测或已变化 " + unavailable + " 处。"
                : "Last 15s by p95 tick time. Showing " + result.size() + " regions. Unmeasured or changed " + unavailable + ".");
        return List.copyOf(result);
    }
}
