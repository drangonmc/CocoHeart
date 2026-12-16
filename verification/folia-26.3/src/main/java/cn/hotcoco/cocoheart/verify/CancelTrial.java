package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 只改变两名测试角色的等级作为信号。是否取消由旧插件自己决定。 */
public final class CancelTrial extends JavaPlugin implements Listener {
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger done = new AtomicInteger();
    private Plugin clock;

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_cancel"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            var manager = Bukkit.getPluginManager();
            require(manager.getPlugin("HiddenCount") == null, "mutable helper loaded");
            clock = manager.getPlugin("PersonalClock");
            getLogger().info("CANCEL_READY clock=" + (clock != null && clock.isEnabled())
                    + " pair=" + manager.isPluginEnabled("TwoPart"));
        }, 6);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player user = event.getPlayer();
        boolean west = user.getName().equals("CocoWest");
        require(west || user.getName().equals("CocoEast"), "role");
        user.setLevel(west ? 11 : 22);
        user.getScheduler().runDelayed(this, initial -> user.teleportAsync(new Location(user.getWorld(),
                west ? -1533.5 : 1538.5, -60, 6.5)).thenAccept(ok -> {
            require(ok, "travel");
            user.getScheduler().runDelayed(this, task -> {
                require(regions.add(TickRegionScheduler.getCurrentRegion().id), "regions merged");
                require(user.performCommand("pair"), "helper");
                if (ready.incrementAndGet() == 2) begin();
            }, null, 25);
        }), null, 8);
    }

    private void begin() {
        require(pending() == 2, "initial");
        var west = Bukkit.getPlayerExact("CocoWest");
        var east = Bukkit.getPlayerExact("CocoEast");
        west.getScheduler().run(this, first -> {
            west.setLevel(31);
            east.getScheduler().runDelayed(this, second -> {
                require(pending() == 1, "cancelled another player's reminder");
                east.sendMessage("EAST-ONLY");
                east.getScheduler().runDelayed(this, end -> {
                    require(pending() == 1, "survivor");
                    east.setLevel(42);
                    for (Player player : new Player[]{west, east}) {
                        player.getScheduler().runDelayed(this, finalCheck -> {
                            require(pending() == 0, "left pending");
                            if (done.incrementAndGet() == 2) getLogger().info("CANCEL_DONE pending=2,1,0 regions=2");
                        }, null, 50);
                    }
                }, null, 27);
            }, null, 26);
        }, null);
    }

    private int pending() {
        try {
            var type = Class.forName("cn.hotcoco.cocoheart.compatibility.MessageTasks");
            return (int) type.getMethod("pending", Plugin.class).invoke(null, clock);
        } catch (ReflectiveOperationException problem) {
            throw new IllegalStateException(problem);
        }
    }

    private static void require(boolean ok, String what) {
        if (!ok) throw new IllegalStateException("cancel " + what);
    }
}
