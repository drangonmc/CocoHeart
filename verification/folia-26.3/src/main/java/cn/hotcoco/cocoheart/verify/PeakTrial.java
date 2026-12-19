package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 限本机平坦白名单世界。每名角色两格物品共同标明身份。只在所属地区读写角色。 */
public final class PeakTrial extends JavaPlugin implements Listener {
    private final String[] inputs = System.getProperty("cocoheart.regionTrial", "").split("-");
    private final int size = Integer.parseInt(inputs[1]);
    private final int sites = Integer.parseInt(inputs[2]);
    private final int pulses = Integer.parseInt(inputs[3]);
    private final boolean reload = inputs[0].equals("read");
    private final AtomicInteger arrived = new AtomicInteger();
    private final AtomicInteger quit = new AtomicInteger();
    private final AtomicInteger finished = new AtomicInteger();
    private final AtomicIntegerArray states = new AtomicIntegerArray(size);
    private volatile boolean running;

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.hasWhitelist()
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_peak"));
        require(size >= sites && size <= 200 && (sites == 1 || sites == 4) && pulses >= 40 && pulses <= 1200);
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("PEAK_READY");
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("invalid isolated peak trial state");
    }

    private int index(Player player) {
        String name = player.getName();
        require(name.matches("CocoPeak[0-9]{3}"));
        return Integer.parseInt(name.substring(8));
    }

    private void inventory(Player player, int index, boolean initial) {
        require(Bukkit.isOwnedByCurrentRegion(player) && player.isConnected());
        var inventory = player.getInventory();
        var slot = new ItemStack(Material.DIAMOND, 1 + index % 50);
        var group = new ItemStack(Material.EMERALD, 1 + index / 50);
        if (initial) {
            require(inventory.isEmpty());
            inventory.setItem(2, slot);
            inventory.setItem(8, group);
        }
        require(slot.equals(inventory.getItem(2)) && group.equals(inventory.getItem(8)));
        require(Arrays.stream(inventory.getContents()).filter(s -> s != null && !s.isEmpty()).count() == 2);
    }

    @EventHandler
    public void capacity(io.papermc.paper.event.player.PlayerServerFullCheckEvent event) {
        // 只记录结果。试验插件从不改写准入决定。
        getLogger().info("PEAK_CAPACITY " + event.getPlayerProfile().getName() + " allowed=" + event.isAllowed());
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        int i = index(player);
        require(states.compareAndSet(i, 0, 1));
        int site = i % sites;
        int local = i / sites;
        var dest = new Location(player.getWorld(), 1536.5 + site * 1536 + 2 * (local % 15), -60, 8.5 + 2 * (local / 15));
        player.setInvulnerable(true);
        player.getScheduler().runDelayed(this, task -> {
            inventory(player, i, !reload);
            player.teleportAsync(dest).thenAccept(ok -> {
                require(ok);
                player.getScheduler().runDelayed(this, ready -> {
                    require(player.getLocation().distanceSquared(dest) < 4 && states.compareAndSet(i, 1, 2));
                    if (i < sites) startClock(player, site);
                    if (arrived.incrementAndGet() == size) {
                        require(quit.get() == 0 && Bukkit.getOnlinePlayers().size() == size);
                        getLogger().info("PEAK_ARRIVED " + size);
                        running = true;
                    }
                }, null, 12);
            });
        }, null, 4);
    }

    private void startClock(Player pilot, int site) {
        long[] intervals = new long[pulses];
        Set<Long> owners = new HashSet<>();
        pilot.getScheduler().runAtFixedRate(this, new java.util.function.Consumer<>() {
            private long last;
            private int completed;

            @Override public void accept(io.papermc.paper.threadedregions.scheduler.ScheduledTask job) {
                if (!running) return;
                require(quit.get() == 0 && Bukkit.isOwnedByCurrentRegion(pilot));
                owners.add(TickRegionScheduler.getCurrentRegion().id);
                long now = System.nanoTime();
                if (last != 0) intervals[completed++] = now - last;
                last = now;
                if (completed != pulses) return;
                job.cancel();
                require(owners.size() == 1);
                Arrays.sort(intervals);
                getLogger().info("PEAK_CLOCK site=" + site + " owner=" + owners.iterator().next()
                        + " count=" + pulses + " median=" + intervals[(pulses - 1) / 2]
                        + " p95=" + intervals[(95 * pulses - 1) / 100] + " p99=" + intervals[(99 * pulses - 1) / 100]
                        + " max=" + intervals[pulses - 1] + " slow=" + Arrays.stream(intervals).filter(n -> n > 100000000).count());
                if (finished.incrementAndGet() == sites) {
                    require(Bukkit.getOnlinePlayers().size() == size && quit.get() == 0);
                    getLogger().info("PEAK_DONE " + size);
                }
            }
        }, null, 1, 1);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        require(finished.get() == sites && states.compareAndSet(index(event.getPlayer()), 2, 3));
        if (quit.incrementAndGet() == size) getLogger().info("PEAK_LEFT " + size);
    }
}
