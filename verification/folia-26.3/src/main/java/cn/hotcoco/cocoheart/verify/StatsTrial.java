package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLongArray;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 同区同伴和两个远区对照。只读本地区角色，计数通过原子变量传递。 */
public final class StatsTrial extends JavaPlugin implements Listener {
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicIntegerArray ticks = new AtomicIntegerArray(4);
    private final AtomicLongArray owners = new AtomicLongArray(4);
    private final int[] x = {1540, 1543, -1540, 3100};
    // 每个地区只向自己的序列追加。退出时一次输出，避免每刻都写日志。
    private final StringBuilder[] clocks = {null, new StringBuilder(), new StringBuilder(), new StringBuilder()};
    private volatile boolean leaving;
    private int after;
    private final String phase = System.getProperty("trial.phase");

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && "cocoheart_trial_stats".equals(Bukkit.getWorlds().getFirst().getName()));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        require(p.getName().matches("StatTrial[0-3]"));
        int site = p.getName().charAt(9) - '0';
        p.setInvulnerable(true);
        p.getScheduler().runDelayed(this, task -> p.teleportAsync(new Location(p.getWorld(), x[site] + .5, -60, 6.5))
                .thenAccept(ok -> {
                    require(ok);
                    p.getScheduler().runDelayed(this, job -> ready(p, site), null, 16);
                }), null, 6);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        if (!"stall".equals(phase)) return;
        int site = event.getPlayer().getName().charAt(9) - '0';
        if (site == 0) leaving = true;
        else getLogger().info("STATS_CLOCK " + site + " " + clocks[site]);
    }

    private void ready(Player p, int site) {
        require(Bukkit.isOwnedByCurrentRegion(p));
        var goods = new ItemStack(Material.EMERALD, 11 + site);
        if ("seed".equals(phase)) {
            p.setStatistic(Statistic.JUMP, 30 + site);
            p.getInventory().setItem(4, goods);
        } else {
            require(goods.equals(p.getInventory().getItem(4)) && p.getInventory().all(Material.EMERALD).size() == 1);
            int expected = 30 + site + (site == 0 && phase.equals("read") ? 1 : 0);
            require(p.getStatistic(Statistic.JUMP) == expected);
            if (site == 0 && phase.equals("stall")) p.setStatistic(Statistic.JUMP, expected + 1);
        }
        long owner = TickRegionScheduler.getCurrentRegion().id;
        owners.set(site, owner);
        p.getScheduler().runAtFixedRate(this, job -> {
            require(Bukkit.isOwnedByCurrentRegion(p) && TickRegionScheduler.getCurrentRegion().id == owner);
            int count = ticks.incrementAndGet(site);
            if (site > 0 && phase.equals("stall")) {
                clocks[site].append(System.currentTimeMillis()).append(',');
                if (site == 1 && leaving && ++after == 12) getLogger().info("STATS_RESUMED");
            }
            if (site == 3 && count % 5 == 0 && ready.get() == 4) {
                getLogger().info("STATS_PROGRESS " + ticks.get(1) + " " + ticks.get(2) + " " + ticks.get(3));
            }
        }, null, 1, 1);
        if (ready.incrementAndGet() == 4) {
            require(owners.get(0) == owners.get(1) && owners.get(1) != owners.get(2)
                    && owners.get(1) != owners.get(3) && owners.get(2) != owners.get(3));
            getLogger().info("STATS_READY " + phase);
        }
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("stats trial");
    }
}
