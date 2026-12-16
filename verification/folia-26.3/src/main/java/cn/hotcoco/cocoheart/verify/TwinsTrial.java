package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 两个地区使用同一套提醒。西边离线后，东边的任务必须继续。 */
public final class TwinsTrial extends JavaPlugin implements Listener {
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final AtomicInteger requested = new AtomicInteger();
    private volatile boolean left;
    private Plugin delay;
    private Plugin ticker;

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_twins"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            delay = Bukkit.getPluginManager().getPlugin("ClassicDelay");
            ticker = Bukkit.getPluginManager().getPlugin("PaperTicker");
            require(delay != null && delay.isEnabled() && ticker != null && ticker.isEnabled(), "plugins unavailable");
            getLogger().info("TWIN_READY");
        }, 5);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var user = event.getPlayer();
        boolean west = user.getName().equals("CocoWest");
        require(west || user.getName().equals("CocoEast"), "unexpected actor");
        user.setLevel(west ? 21 : 42);
        user.getScheduler().runDelayed(this, task -> user.teleportAsync(
                new Location(user.getWorld(), west ? -1533.5 : 1538.5, -60, 6.5)).thenAccept(ok -> {
            require(ok, "arrival");
            user.getScheduler().runDelayed(this, arrived -> {
                require(regions.add(TickRegionScheduler.getCurrentRegion().id), "regions merged");
                user.getScheduler().runAtFixedRate(this, wait -> {
                    if (regions.size() != 2) return;
                    wait.cancel();
                    require(user.performCommand("remind"), "command");
                    if (requested.incrementAndGet() == 2) {
                        Bukkit.getGlobalRegionScheduler().runDelayed(this, sample -> {
                            require(pending(delay) == 2 && pending(ticker) == 2, "both players scheduled");
                            getLogger().info("TWIN_DROP tasks=4");
                        }, 12);
                    }
                    if (!west) user.getScheduler().runDelayed(this, check -> {
                        require(left && pending(delay) == 0 && pending(ticker) == 1, "second player lost");
                        getLogger().info("TWIN_DONE delayed=0 repeating=1");
                    }, null, 98);
                }, null, 1, 1);
            }, null, 4);
        }), null, 8);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        if (!event.getPlayer().getName().equals("CocoWest")) return;
        require(pending(delay) == 1 && pending(ticker) == 1, "cross-player cancellation");
        left = true;
        getLogger().info("TWIN_QUIT tasks=2");
    }

    private static int pending(Plugin plugin) {
        try {
            return (int) Class.forName("cn.hotcoco.cocoheart.compatibility.MessageTasks")
                    .getMethod("pending", Plugin.class).invoke(null, plugin);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("two player timer " + message);
    }
}
