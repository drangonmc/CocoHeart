package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** 每地由一名看守者在本地区逐刻操作。只有就绪和结束计数在地区间共享。 */
final class BaseMachines {
    private final JavaPlugin plugin;
    private final ServerLevel level;
    private final String stage;
    private final String prefix;
    private final long origin = System.nanoTime();
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger finished = new AtomicInteger();
    private final AtomicInteger startedSites = new AtomicInteger();
    private final Set<Long> owners = ConcurrentHashMap.newKeySet();
    private final List<Site> sites = new ArrayList<>();

    BaseMachines(JavaPlugin plugin, ServerLevel level, String stage, String prefix) {
        this.plugin = plugin;
        this.level = level;
        this.stage = stage;
        this.prefix = prefix;
        for (int i = 0; i < 4; i++) sites.add(new Site(i));
    }

    static void check(boolean state, String reason) {
        if (!state) throw new IllegalStateException("bases " + reason);
    }

    long elapsed() { return System.nanoTime() - origin; }
    boolean running() { return startedSites.get() == 4 && finished.get() == 0; }
    boolean done() { return finished.get() == 4; }

    void start(Player actor, int id, BooleanSupplier present) {
        sites.get(id).waitForChunks(actor, present);
    }

    private final class Site {
        private final int id;
        private final int x;
        private final Map<Integer, List<String>> tasks = new HashMap<>();
        private final int expected;
        private final List<Long> intervals = new ArrayList<>();
        private int last;
        private int step;
        private int waiting;
        private int checks;
        private int differences;
        private long owner;
        private boolean standing;
        private long started;
        private long previousTick;
        private long previousTime;

        Site(int id) {
            this.id = id;
            this.x = (id + 1) * 1536;
            try (var reader = new BufferedReader(new InputStreamReader(
                    plugin.getResource(prefix + "site-" + id + ".txt"), StandardCharsets.UTF_8))) {
                expected = Integer.parseInt(reader.readLine());
                for (String line : reader.lines().toList()) {
                    int tick = Integer.parseInt(line.substring(0, line.indexOf(' ')));
                    tasks.computeIfAbsent(tick, key -> new ArrayList<>()).add(line);
                    last = Math.max(last, tick);
                }
            } catch (IOException error) {
                throw new IllegalStateException("missing plan", error);
            }
        }

        boolean active() {
            var world = level.getWorld();
            for (int cx = x >> 4; cx < (x >> 4) + 3; cx++) {
                for (int cz = 96; cz < 98; cz++) {
                    if (!Bukkit.isOwnedByCurrentRegion(world, cx, cz)
                            || !level.isPositionTickingWithEntitiesLoaded(ChunkPos.pack(cx, cz))) return false;
                }
            }
            return true;
        }

        long percentile(int percent) {
            return intervals.get((percent * intervals.size() - 1) / 100);
        }

        void waitForChunks(Player player, BooleanSupplier present) {
            player.getScheduler().runAtFixedRate(plugin, task -> {
                check(Bukkit.isOwnedByCurrentRegion(player) && player.isConnected()
                        && present.getAsBoolean(),
                        "position or inventory " + id);
                if (step == 0) {
                    check(++waiting < 600, "warmup");
                    if (!standing && waiting >= 40 && active()) {
                        standing = true;
                        ready.incrementAndGet();
                    }
                    if (ready.get() != 4) return;
                    owner = TickRegionScheduler.getCurrentRegion().id;
                    check(owners.add(owner), "shared ticking region");
                    started = System.nanoTime();
                    startedSites.incrementAndGet();
                }
                check(active() && TickRegionScheduler.getCurrentRegion().id == owner, "region changed " + id + " " + step);
                long tick = TickRegionScheduler.getCurrentRegion().getData().getRegionSchedulingHandle().getCurrentTick();
                long now = System.nanoTime();
                if (step > 0) {
                    check(tick == previousTick + 1, "missed step");
                    intervals.add(now - previousTime);
                }
                previousTime = now;
                previousTick = tick;
                for (String line : tasks.getOrDefault(step, List.of())) {
                    String[] fields = line.split(" ");
                    if (!fields[1].equals("put") && !fields[1].equals("seed")) checks++;
                    if (!MachineTrial.executeAt(level, line, fields)) {
                        if (differences++ < 10) plugin.getLogger().warning("BASE_DIFF " + id + " " + line);
                    }
                }
                if (step++ == last) {
                    task.cancel();
                    check(checks == expected && expected > 0 && intervals.size() == last, "sample count");
                    intervals.sort(null);
                    plugin.getLogger().info("BASE_RESULT " + id + " region=" + owner + " warm=" + waiting + " ticks=" + last
                            + " checks=" + checks + " diff=" + differences + " first=" + (started - origin)
                            + " last=" + (now - origin) + " median=" + percentile(50)
                            + " p95=" + percentile(95) + " p99=" + percentile(99)
                            + " max=" + intervals.getLast() + " over=" + intervals.stream().filter(v -> v > 100000000L).count());
                    if (finished.incrementAndGet() == 4) plugin.getLogger().info("BASE_DONE " + stage);
                }
            }, null, 2, 1);
        }
    }
}
