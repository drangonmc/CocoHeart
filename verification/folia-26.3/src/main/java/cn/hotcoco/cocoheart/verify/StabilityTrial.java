package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.management.ManagementFactory;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import jdk.jfr.Event;
import jdk.jfr.Name;
import jdk.jfr.Recording;
import jdk.jfr.StackTrace;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.core.Direction;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 本机专用。每轮四地各跑 160 刻，真实卸载后另测内存，绝不在计时期间要求回收。 */
public final class StabilityTrial extends JavaPlugin {
    private static final int Z = 96;
    private static final int TICKS = 160;
    private static final int ROWS = 96;
    private final List<Site> sites = List.of(new Site(24), new Site(104), new Site(184), new Site(264));
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger done = new AtomicInteger();
    private int rounds;
    private int cycle;
    private World world;
    private ServerLevel level;
    private Recording recording;
    private boolean measureRetention;
    private int collectEvery;
    private long started;
    private boolean soak;
    private boolean histograms;
    private boolean period;

    @Name("cocoheart.Interval")
    @StackTrace(false)
    public static final class Interval extends Event {
        public int site;
        public int round;
        public long region;
        public long thread;
        public boolean scan;
        public long gapNs;
    }

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_stability"));
        level = ((CraftWorld) world).getHandle();
        String[] mode = System.getProperty("cocoheart.regionTrial", "").split("-");
        histograms = mode[0].equals("histogram");
        soak = histograms || mode[0].equals("soak");
        period = mode[0].equals("period");
        require(soak ? mode.length == 3 :
                mode.length == 2 && (period || mode[0].equals("trace") || mode[0].equals("retain")));
        rounds = Integer.parseInt(mode[1]);
        require(rounds > 0);
        measureRetention = mode[0].equals("retain");
        started = System.nanoTime();
        if (soak) {
            // 长测只保留每轮汇总，不把持续数天的逐刻记录堆进内存。
            collectEvery = Integer.parseInt(mode[2]);
            require(collectEvery >= 0);
            Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> start(), 20);
            return;
        }
        recording = new Recording();
        recording.enable(Interval.class).withoutStackTrace();
        recording.enable("jdk.GCPhasePause").withThreshold(Duration.ZERO);
        recording.enable("jdk.GCHeapSummary");
        for (String event : List.of("JavaMonitorEnter", "ThreadPark", "FileWrite", "FileForce", "FileRead")) {
            recording.enable("jdk." + event).withThreshold(Duration.ofMillis(1)).withStackTrace();
        }
        recording.setMaxSize(128L * 1024 * 1024);
        recording.start();
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> start(), 20);
    }

    private void start() {
        cycle++;
        ready.set(0);
        done.set(0);
        for (Site site : sites) {
            site.hold(true);
            site.later(site::load, 8);
        }
    }

    private void release() {
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            var ids = new HashSet<Long>();
            for (Site site : sites) {
                require(ids.add(site.region));
                site.hold(false);
            }
            var polls = new AtomicInteger();
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
                require(polls.incrementAndGet() <= 300);
                if (sites.stream().anyMatch(Site::loaded)) return;
                task.cancel();
                Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> idle(), 15);
            }, 3, 3);
        });
    }

    private void idle() {
        require(sites.stream().noneMatch(Site::loaded));
        var memory = ManagementFactory.getMemoryMXBean();
        long before = memory.getHeapMemoryUsage().getUsed();
        long collections = collections();
        boolean requested = measureRetention || (collectEvery > 0 && cycle % collectEvery == 0);
        if (requested) memory.gc();
        long after = memory.getHeapMemoryUsage().getUsed();
        int live = 0;
        for (Site site : sites) {
            if (site.chunk.get() != null) live++;
            if (site.hopper.get() != null) live++;
        }
        String idle = "STABILITY_IDLE round=" + cycle + " before=" + before + " after=" + after
                + " collections=" + (collections() - collections) + " weakLive=" + live
                + " holders=" + level.moonrise$getChunkTaskScheduler().chunkHolderManager.size();
        if (soak) {
            long direct = ManagementFactory.getPlatformMXBeans(java.lang.management.BufferPoolMXBean.class)
                    .stream().filter(pool -> pool.getName().equals("direct")).mapToLong(pool -> pool.getMemoryUsed()).sum();
            idle += " requested=" + (requested ? 1 : 0) + " elapsedMs=" + (System.nanoTime() - started) / 1_000_000
                    + " direct=" + direct + " threads=" + ManagementFactory.getThreadMXBean().getThreadCount()
                    + " gcTotal=" + collections() + " over75=" + sites.stream().mapToInt(s -> s.slow).sum()
                    + " worstNs=" + sites.stream().mapToLong(s -> s.worst).max().orElseThrow();
        }
        getLogger().info(idle);
        if (histograms && requested) histogram();
        if (cycle < rounds) {
            start();
        } else {
            // 最后再载入一次，核对最后一轮的保存结果。
            done.set(0);
            for (Site site : sites) {
                site.hold(true);
                site.later(() -> {
                    site.readBack();
                    if (done.incrementAndGet() == sites.size()) finish();
                }, 10);
            }
        }
    }

    // 只在专用的退载分析服统计自身对象类别。原始类名列表不进公开仓库。
    private void histogram() {
        try {
            var diagnostic = new javax.management.ObjectName("com.sun.management:type=DiagnosticCommand");
            var data = ManagementFactory.getPlatformMBeanServer().invoke(diagnostic, "gcClassHistogram",
                    new Object[]{new String[]{"-all"}}, new String[]{"[Ljava.lang.String;"});
            java.nio.file.Files.writeString(Path.of("idle-" + cycle + ".txt"), (String) data);
        } catch (javax.management.JMException | IOException failure) {
            throw new IllegalStateException("cannot capture idle histogram", failure);
        }
    }

    private long collections() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b -> b.getCollectionCount()).sum();
    }

    private void finish() {
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            if (recording != null) {
                recording.stop();
                try {
                    recording.dump(Path.of("stability.jfr"));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                } finally {
                    recording.close();
                }
            }
            getLogger().info("STABILITY_DONE rounds=" + cycle + " transfers=" + (long) cycle * ROWS * 20 * (period ? 3 * 38 : 4));
        });
    }

    @Override
    public void onDisable() {
        if (recording != null) recording.close();
    }

    private final class Site {
        private final int x;
        private long region;
        private long previous;
        private long lastScan;
        private int step;
        private int slow;
        private long worst;
        private Interval interval;
        private WeakReference<Object> chunk;
        private WeakReference<Object> hopper;
        private boolean control;

        Site(int x) {
            this.x = x;
        }

        void hold(boolean enabled) {
            world.setChunkForceLoaded(x, Z, enabled);
            world.setChunkForceLoaded(x + 1, Z, enabled);
        }

        boolean loaded() {
            var manager = level.moonrise$getChunkTaskScheduler().chunkHolderManager;
            return manager.getChunkHolder(x, Z) != null || manager.getChunkHolder(x + 1, Z) != null;
        }

        void later(Runnable job, int delay) {
            Bukkit.getRegionScheduler().runDelayed(StabilityTrial.this, world, x, Z, task -> job.run(), delay);
        }

        BlockPos pos(int i) {
            return new BlockPos(x * 16 + 15, 70 + i / 16 * 3, Z * 16 + i % 16);
        }

        void load() {
            require(Bukkit.isOwnedByCurrentRegion(world, x + 1, Z));
            chunk = new WeakReference<>(level.getChunk(x, Z));
            level.getChunk(x + 1, Z);
            control = period && x == 264;
            if (cycle > 1) readBack();
            refill(cycle == 1);
            hopper = new WeakReference<>(level.getBlockEntity(pos(0)));
            if (ready.incrementAndGet() == sites.size()) sites.forEach(Site::begin);
        }

        private void refill(boolean build) {
            for (int i = 0; i < ROWS; i++) {
                var from = pos(i);
                if (build) {
                    level.setBlock(from.east(), Blocks.BARREL.defaultBlockState(), 2);
                    level.setBlock(from, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.EAST), 2);
                }
                var source = (HopperBlockEntity) level.getBlockEntity(from);
                var target = (Container) level.getBlockEntity(from.east());
                source.setCooldown(1_000_000);
                source.setItem(0, new ItemStack(Items.DIAMOND, 64));
                target.setItem(0, ItemStack.EMPTY);
                for (int slot = 1; slot <= 8; slot++) target.setItem(slot, new ItemStack(Items.DIRT, slot));
                source.setChanged();
                target.setChanged();
            }
        }

        private void resumeTransfers() {
            if (control) return;
            for (int i = 0; i < ROWS; i++) {
                ((HopperBlockEntity) level.getBlockEntity(pos(i))).setCooldown(0);
            }
        }

        private void begin() {
            Bukkit.getRegionScheduler().runAtFixedRate(StabilityTrial.this, world, x, Z, task -> {
                var here = TickRegionScheduler.getCurrentRegion();
                long scan = level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(x, Z).lastAutoSave;
                long now = System.nanoTime();
                if (previous == 0) {
                    region = here.id;
                    step = 0;
                    slow = 0;
                    worst = 0;
                    resumeTransfers();
                } else {
                    require(region == here.id);
                    if (soak) {
                        worst = Math.max(worst, now - previous);
                        if (now - previous > 75_000_000L) slow++;
                    } else {
                        interval.end();
                        interval.scan = lastScan != scan;
                        interval.gapNs = now - previous;
                        interval.commit();
                    }
                    step++;
                    if (period && step % TICKS == 0 && step < TICKS * 38) {
                        // 连续保持区块活跃。上一批核对完整后再补货，第四处只观察，不搬运。
                        readBack();
                        if (!control) {
                            refill(false);
                            resumeTransfers();
                        }
                        if (x == 24 && step % 960 == 0) getLogger().info("STABILITY_PROGRESS ticks=" + step);
                    }
                    if (step == (period ? TICKS * 38 : TICKS)) {
                        interval = null;
                        previous = 0;
                        task.cancel();
                        for (int i = 0; i < ROWS; i++) {
                            var source = (HopperBlockEntity) level.getBlockEntity(pos(i));
                            source.setCooldown(1_000_000);
                            source.setChanged();
                        }
                        readBack();
                        if (done.incrementAndGet() == sites.size()) release();
                        return;
                    }
                }
                lastScan = scan;
                previous = now;
                if (soak) return;
                interval = new Interval();
                interval.site = x;
                interval.round = cycle;
                interval.thread = Thread.currentThread().threadId();
                interval.region = region;
                interval.begin();
            }, 1, 1);
        }

        void readBack() {
            for (int i = 0; i < ROWS; i++) {
                var source = (HopperBlockEntity) level.getBlockEntity(pos(i));
                var target = (Container) level.getBlockEntity(pos(i).east());
                PerformanceTrial.check(new PerformanceTrial.Lane[]{
                        new PerformanceTrial.Lane(source, target)}, control ? 0 : 20);
            }
        }
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("stability fixture failed");
    }
}
