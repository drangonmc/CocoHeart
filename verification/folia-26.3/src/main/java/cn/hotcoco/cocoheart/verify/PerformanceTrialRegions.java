package cn.hotcoco.cocoheart.verify;

import static cn.hotcoco.cocoheart.verify.PerformanceTrial.require;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;

/** 四个本地测试角色。站点只访问自己的地区，每个场景等所有参与者结束才换下一组。 */
public final class PerformanceTrialRegions implements Listener {
    private static final int WARMUP = 24;
    private static final int SAMPLES = 120;
    private static final int Z = 96;
    private final PerformanceTrial plugin;
    private final World world;
    private final ServerLevel level;
    private final Map<Integer, Player> players = new ConcurrentHashMap<>();
    private final AtomicInteger joined = new AtomicInteger();
    private final AtomicInteger generated = new AtomicInteger();
    private final int cycles;
    private int cycle;
    private int totalLanes;

    private enum Scene {
        SOLO, CROWD, SPREAD, LOCAL, CROSS, PARALLEL, BLOCKED, QUIET;

        int count() {
            return this == SOLO ? 1 : 4;
        }

        int lanes(int site) {
            return switch (this) {
                case LOCAL, CROSS, BLOCKED -> site == 0 ? PerformanceTrial.LANES : 0;
                case PARALLEL -> PerformanceTrial.LANES / 4;
                default -> 0;
            };
        }

        int x(int site) {
            return this == CROWD ? 24 : 24 + site * 80;
        }
    }

    PerformanceTrialRegions(PerformanceTrial plugin, World world, int cycles) {
        this.plugin = plugin;
        this.world = world;
        this.level = ((CraftWorld) world).getHandle();
        this.cycles = cycles;
    }

    @EventHandler
    public void loaded(ChunkLoadEvent event) {
        if (event.getWorld() == world && event.isNewChunk()) generated.incrementAndGet();
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        String name = player.getName();
        require(name.matches("CocoLoad[0-3]"), "unexpected participant");
        int site = name.charAt(name.length() - 1) - '0';
        require(players.putIfAbsent(site, player) == null, "duplicate participant");
        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
            int count = joined.incrementAndGet();
            if (count == 1) {
                require(site == 0, "first participant");
                start(Scene.SOLO);
            } else if (count == 4) {
                require(players.size() == 4, "incomplete roster");
                start(Scene.CROWD);
            }
        });
    }

    private void log(String message) {
        plugin.getLogger().info("PERF_" + message);
    }

    private void start(Scene scene) {
        var ready = new AtomicInteger(scene.count());
        var remaining = new AtomicInteger(scene.count());
        int before = generated.get();
        long start = System.nanoTime();
        for (int i = 0; i < scene.count(); i++) {
            int site = i;
            Player player = players.get(site);
            totalLanes += scene.lanes(site);
            player.getScheduler().runDelayed(plugin, task -> {
                player.setInvulnerable(true);
                Runnable arrived = () -> {
                    if (ready.decrementAndGet() == 0) {
                        log("START " + cycle + " " + scene + " players=" + players.size() + " generated="
                                + (generated.get() - before) + " readyNs=" + (System.nanoTime() - start));
                        for (int slot = 0; slot < scene.count(); slot++) {
                            new Window(scene, slot, remaining).begin();
                        }
                    }
                };
                if (scene == Scene.SOLO || scene == Scene.CROWD || scene == Scene.SPREAD) {
                    var destination = new Location(world, scene.x(site) * 16 + 4.5 + site * 2, -60, Z * 16 + 8.5);
                    player.teleportAsync(destination).whenComplete((ok, failure) -> {
                        if (failure != null || !Boolean.TRUE.equals(ok)) {
                            plugin.getLogger().severe("failed to enter benchmark site " + site);
                        } else {
                            player.getScheduler().runDelayed(plugin, ignored -> arrived.run(), null, 10);
                        }
                    });
                } else {
                    arrived.run();
                }
            }, null, 3);
        }
    }

    private void finish(Scene scene) {
        require(players.size() == scene.count(), "player count changed");
        var memory = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long collections = 0;
        long pause = 0;
        for (var gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            collections += gc.getCollectionCount();
            pause += gc.getCollectionTime();
        }
        long process = ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class).getProcessCpuTime();
        log("END " + cycle + " " + scene + " heap=" + memory.getUsed() + " gc=" + collections
                + " gcMs=" + pause + " processNs=" + process + " timeNs=" + System.nanoTime());
        if (scene == Scene.SOLO) {
            log("JOIN_OTHERS");
        } else if (scene != Scene.QUIET) {
            start(Scene.values()[scene.ordinal() + 1]);
        } else if (++cycle < cycles) {
            start(Scene.CROWD);
        } else {
            log("DONE regions cycles=" + cycle + " lanes=" + totalLanes);
        }
    }

    private final class Window {
        final Scene scene;
        final int site;
        final int x;
        final AtomicInteger remaining;
        final long[] intervals = new long[SAMPLES];
        final StringBuilder saves = new StringBuilder();
        PerformanceTrial.Lane[] lanes;
        long region;
        long last;
        long lastSave;
        long first;
        int tick;

        Window(Scene scene, int site, AtomicInteger remaining) {
            this.scene = scene;
            this.site = site;
            this.remaining = remaining;
            this.x = scene.x(site);
        }

        void begin() {
            Bukkit.getRegionScheduler().runAtFixedRate(plugin, world, x, Z, task -> {
                if (sample()) {
                    task.cancel();
                    if (remaining.decrementAndGet() == 0) {
                        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> finish(scene));
                    }
                }
            }, 1, 1);
        }

        boolean sample() {
            long now = System.nanoTime();
            var current = TickRegionScheduler.getCurrentRegion();
            var player = players.get(site);
            require(Bukkit.isOwnedByCurrentRegion(player) && player.isOnline()
                    && player.getWorld() == world && player.getLocation().getBlockX() >> 4 == x
                    && player.getLocation().getBlockZ() >> 4 == Z, "player left station");
            var holder = level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(x, Z);
            if (tick == 0) {
                region = current.id;
                lastSave = holder.lastAutoSave;
                lanes = PerformanceTrial.warehouse(level, x, Z, scene.lanes(site), scene != Scene.LOCAL, false);
                if (scene == Scene.BLOCKED) {
                    for (var lane : lanes) {
                        for (int slot = 0; slot < lane.barrel().getContainerSize(); slot++) {
                            lane.barrel().setItem(slot, new ItemStack(Items.DIRT, 1));
                        }
                    }
                }
            }
            require(current.id == region, "station changed region during sample");
            if (tick == WARMUP) first = now;
            if (tick > WARMUP) intervals[tick - WARMUP - 1] = now - last;
            if (lastSave != holder.lastAutoSave) {
                lastSave = holder.lastAutoSave;
                if (tick > WARMUP) saves.append(tick - WARMUP - 1).append(',');
            }
            last = now;
            if (tick++ < WARMUP + SAMPLES) return false;
            var report = current.getData().getRegionSchedulingHandle().getTickReport5s(now);
            require(report != null, "missing 5s report");
            double mspt = report.timePerTickData().segmentAll().average() / 1e6;
            double tps = report.tpsData().segmentAll().average();
            verifyAndPark();
            String label = cycle + " " + scene + " " + site;
            log("SITE " + label + " region=" + region + " mspt=" + mspt + " tps=" + tps
                    + " first=" + first + " end=" + now + " lanes=" + lanes.length + " scans=" + saves);
            log("GAPS " + label + "=" + Arrays.toString(intervals));
            return true;
        }

        void verifyAndPark() {
            if (scene == Scene.BLOCKED) {
                for (var lane : lanes) {
                    require(lane.hopper().getItem(0).getCount() == 64 && lane.hopper().getItem(0).is(Items.DIAMOND),
                            "blocked transfer");
                    for (int i = 0; i < lane.barrel().getContainerSize(); i++) {
                        var item = lane.barrel().getItem(i);
                        require(item.getCount() == 1 && item.is(Items.DIRT), "blocked contents");
                    }
                }
            } else {
                PerformanceTrial.check(lanes, (WARMUP + SAMPLES) / 8);
            }
            for (var lane : lanes) {
                lane.hopper().setCooldown(1_000_000);
                lane.hopper().clearContent();
                lane.barrel().clearContent();
                // clearContent 只清内存。下一轮的角色离开再返回，读回的也必须是空仓。
                lane.hopper().setChanged();
                lane.barrel().setChanged();
            }
        }
    }
}
