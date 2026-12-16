package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 仅观察原版发布插件自己发送的消息，不代它广播。 */
public final class BulletinTrial extends JavaPlugin implements Listener {
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger done = new AtomicInteger();
    private World world;
    private Plugin publisher;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_bulletin"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            publisher = Bukkit.getPluginManager().getPlugin("SimpleAnnouncer");
            boolean enabled = publisher != null && publisher.isEnabled();
            if (enabled) require(!publisher.getPluginMeta().isFoliaSupported(), "changed declaration");
            getLogger().info("BULLETIN_READY active=" + enabled);
        }, 8);
    }

    @EventHandler
    public void sent(org.bukkit.event.server.BroadcastMessageEvent event) {
        var names = event.getRecipients().stream().filter(p -> p instanceof org.bukkit.entity.Player)
                .map(p -> p.getName()).sorted().toList();
        getLogger().info("BULLETIN_TARGETS " + names + " cancelled=" + event.isCancelled());
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var user = event.getPlayer();
        user.setInvulnerable(true);
        boolean west = user.getName().equals("CocoWest");
        require(west || user.getName().equals("CocoEast"), "actor");
        user.getScheduler().runDelayed(this, t -> user.teleportAsync(new Location(world, west ? -1535.5 : 1536.5,
                -60, 6.5)).thenAccept(ok -> {
            require(ok, "travel");
            user.getScheduler().runDelayed(this, arrived -> {
                require(regions.add(TickRegionScheduler.getCurrentRegion().id), "merged regions");
                getLogger().info("BULLETIN_ACCESS " + user.getName() + " "
                        + user.hasPermission("bukkit.broadcast.user"));
                user.sendMessage("BULLETIN-START");
                if (ready.incrementAndGet() == 2) {
                    Bukkit.getGlobalRegionScheduler().runDelayed(this, stop -> {
                        Bukkit.getPluginManager().disablePlugin(publisher);
                        require(!publisher.isEnabled(), "stop");
                        for (String name : Set.of("CocoWest", "CocoEast")) {
                            var player = Bukkit.getPlayerExact(name);
                            require(player != null, "player left");
                            player.getScheduler().runDelayed(this, after -> {
                                player.sendMessage("BULLETIN-STOP");
                                player.getScheduler().runDelayed(this, last -> {
                                    if (done.incrementAndGet() == 2) getLogger().info("BULLETIN_DONE disabled=true waited=1240");
                                }, null, 1240);
                            }, null, 5);
                        }
                    }, 2460);
                }
            }, null, 10);
        }), null, 8);
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new IllegalStateException("bulletin " + reason);
    }
}
