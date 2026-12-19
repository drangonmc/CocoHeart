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
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 四座基地各自推进。只交换就绪信号，不从另一区域读取世界、玩家或容器。 */
public final class BasesTrial extends JavaPlugin implements Listener {
    private final String stage = System.getProperty("trial.stage", "");
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger finished = new AtomicInteger();
    private final Set<Long> owners = ConcurrentHashMap.newKeySet();
    private final Set<Integer> joined = ConcurrentHashMap.newKeySet();
    private final List<Site> sites = new ArrayList<>();
    private ServerLevel level;
    private final long origin = System.nanoTime();

    private static void check(boolean state, String reason) {
        if (!state) throw new IllegalStateException("bases " + reason);
    }

    @Override public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        check(Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist()
                && world.getName().equals("cocoheart_trial_bases") && List.of("build", "refill", "verify").contains(stage), "fixture");
        level = ((CraftWorld) world).getHandle();
        for (int i = 0; i < 4; i++) sites.add(new Site(i));
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("BASE_READY " + stage);
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var actor = event.getPlayer();
        int id = List.of("CocoBase0", "CocoBase1", "CocoBase2", "CocoBase3").indexOf(actor.getName());
        check(id >= 0 && joined.add(id), "actor");
        actor.setInvulnerable(true);
        actor.setAllowFlight(true);
        actor.setFlying(true);
        Site site = sites.get(id);
        actor.getScheduler().runDelayed(this, task -> {
            if (stage.equals("build")) {
                check(actor.getInventory().isEmpty(), "new inventory");
                actor.getInventory().setItem(7, site.marker());
                actor.teleportAsync(site.point()).thenAccept(ok -> {
                    check(ok, "teleport");
                    site.waitForChunks(actor);
                });
            } else site.waitForChunks(actor);
        }, null, 6);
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
                    getResource("site-" + id + ".txt"), StandardCharsets.UTF_8))) {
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

        Location point() { return new Location(level.getWorld(), x + 23.5, 94, 1551.5); }

        ItemStack marker() { return new ItemStack(Material.EMERALD, 11 + id); }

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

        void waitForChunks(Player player) {
            player.getScheduler().runAtFixedRate(BasesTrial.this, task -> {
                check(Bukkit.isOwnedByCurrentRegion(player) && player.isConnected()
                        && player.getLocation().distanceSquared(point()) < 1 && marker().equals(player.getInventory().getItem(7)),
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
                        if (differences++ < 10) getLogger().warning("BASE_DIFF " + id + " " + line);
                    }
                }
                if (step++ == last) {
                    task.cancel();
                    check(checks == expected && expected > 0 && intervals.size() == last, "sample count");
                    intervals.sort(null);
                    getLogger().info("BASE_RESULT " + id + " region=" + owner + " warm=" + waiting + " ticks=" + last
                            + " checks=" + checks + " diff=" + differences + " first=" + (started - origin)
                            + " last=" + (now - origin) + " median=" + percentile(50)
                            + " p95=" + percentile(95) + " p99=" + percentile(99)
                            + " max=" + intervals.getLast() + " over=" + intervals.stream().filter(v -> v > 100000000L).count());
                    if (finished.incrementAndGet() == 4) getLogger().info("BASE_DONE " + stage);
                }
            }, null, 2, 1);
        }
    }
}
