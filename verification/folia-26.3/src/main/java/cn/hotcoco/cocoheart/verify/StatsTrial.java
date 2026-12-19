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
public class StatsTrial extends JavaPlugin implements Listener {
    private final String layout = System.getProperty("trial.layout", "single");
    private final boolean spread = layout.equals("spread");
    private final int size = layout.equals("single") ? 4 : 7;
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicIntegerArray ticks = new AtomicIntegerArray(size);
    private final AtomicLongArray owners = new AtomicLongArray(size);
    private final int[] x = {1540, 1543, -1540, 3100, 1545, spread ? -1543 : 1547, spread ? 3104 : 1549};
    private final AtomicInteger departing = new AtomicInteger();
    private final int[] after = new int[4];
    private final String phase = System.getProperty("trial.phase");

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && "cocoheart_trial_stats".equals(Bukkit.getWorlds().getFirst().getName()));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        require(p.getName().matches("StatTrial[0-6]"));
        int site = p.getName().charAt(9) - '0';
        p.setInvulnerable(true);
        p.getScheduler().runDelayed(this, task -> p.teleportAsync(new Location(p.getWorld(), x[site] + .5, -60, 6.5))
                .thenAccept(ok -> {
                    require(ok);
                    p.getScheduler().runDelayed(this, job -> beforeReady(p, site, () -> ready(p, site)), null, 16);
                }), null, 6);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        if (!"stall".equals(phase)) return;
        int site = event.getPlayer().getName().charAt(9) - '0';
        if (site == 0 || site >= 4) {
            if (Boolean.getBoolean("trial.saveOnQuit")) event.getPlayer().saveData();
            departing.incrementAndGet();
        }
    }

    protected void beforeReady(Player player, int index, Runnable next) {
        next.run();
    }

    private void ready(Player p, int site) {
        require(Bukkit.isOwnedByCurrentRegion(p));
        var goods = new ItemStack(Material.EMERALD, 11 + site);
        if ("seed".equals(phase)) {
            p.setStatistic(Statistic.JUMP, 30 + site);
            p.getInventory().setItem(4, goods);
        } else {
            require(goods.equals(p.getInventory().getItem(4)) && p.getInventory().all(Material.EMERALD).size() == 1);
            boolean leaving = site == 0 || site >= 4;
            int expected = 30 + site + (leaving && phase.equals("read") ? 1 : 0);
            require(p.getStatistic(Statistic.JUMP) == expected);
            if (leaving && phase.equals("stall")) {
                p.setStatistic(Statistic.JUMP, expected + 1);
                if (size == 7) p.getInventory().setItem(6, new ItemStack(Material.GOLD_INGOT, site + 1));
            }
            if (size == 7 && phase.equals("read")) {
                if (leaving) require(new ItemStack(Material.GOLD_INGOT, site + 1).equals(p.getInventory().getItem(6)));
                require(p.getInventory().all(Material.GOLD_INGOT).size() == (leaving ? 1 : 0));
            }
        }
        long owner = TickRegionScheduler.getCurrentRegion().id;
        owners.set(site, owner);
        p.getScheduler().runAtFixedRate(this, job -> {
            require(Bukkit.isOwnedByCurrentRegion(p) && TickRegionScheduler.getCurrentRegion().id == owner);
            int count = switch (site) {
                case 1 -> tickOne();
                case 2 -> tickTwo();
                case 3 -> tickThree();
                default -> ticks.incrementAndGet(site);
            };
            if (site > 0 && site < 4 && phase.equals("stall")) {
                if (departing.get() == size - 3 && ++after[site] == 12) getLogger().info("STATS_RESUMED " + site);
            }
            if (site == 3 && count % 5 == 0 && ready.get() == size) {
                getLogger().info("STATS_PROGRESS " + ticks.get(1) + " " + ticks.get(2) + " " + ticks.get(3));
            }
        }, null, 1, 1);
        if (ready.incrementAndGet() == size) {
            require(owners.get(0) == owners.get(1) && owners.get(1) != owners.get(2)
                    && owners.get(1) != owners.get(3) && owners.get(2) != owners.get(3));
            if (size == 7) {
                require(owners.get(4) == owners.get(1) && owners.get(5) == owners.get(spread ? 2 : 1)
                        && owners.get(6) == owners.get(spread ? 3 : 1));
            }
            getLogger().info("STATS_READY " + phase);
        }
    }

    // 三个独立记录点均使用 Java 记录器自身的时钟。
    private int tickOne() { return ticks.incrementAndGet(1); }
    private int tickTwo() { return ticks.incrementAndGet(2); }
    private int tickThree() { return ticks.incrementAndGet(3); }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("stats trial");
    }
}
