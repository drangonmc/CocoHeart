package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.server.BroadcastMessageEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.java.JavaPlugin;

/** 两名普通玩家。先发默认公告，再拒绝一人、取消整条消息，最后移除拒绝。 */
public final class AudienceTrial extends JavaPlugin implements Listener {
    private final AtomicInteger arrivals = new AtomicInteger();
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private boolean defaults;
    private boolean cancel;

    @Override
    public void onEnable() {
        require(Bukkit.getIp().equals("127.0.0.1") && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_audience"), "scope");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, t -> {
            var perm = new Permission("cocoheart.demo.audience", PermissionDefault.TRUE);
            Bukkit.getPluginManager().addPermission(perm);
            defaults = matches(perm, true, true);
            for (var value : new PermissionDefault[]{PermissionDefault.OP, PermissionDefault.NOT_OP,
                    PermissionDefault.TRUE, PermissionDefault.FALSE}) {
                perm.setDefault(value);
                defaults &= matches(perm, value.getValue(true), value.getValue(false));
            }
            getLogger().info("AUDIENCE_READY defaults=" + defaults);
        }, 6);
    }

    private boolean matches(Permission p, boolean op, boolean regular) {
        var manager = Bukkit.getPluginManager();
        boolean a = manager.getDefaultPermissions(true).contains(p);
        boolean b = manager.getDefaultPermissions(false).contains(p);
        getLogger().info("AUDIENCE_DEFAULT " + p.getDefault().name() + " op=" + a + " regular=" + b);
        return a == op && b == regular;
    }

    @EventHandler
    public void broadcast(BroadcastMessageEvent event) {
        if (cancel) event.setCancelled(true);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        boolean west = p.getName().equals("CocoWest");
        require(!p.isOp() && (west || p.getName().equals("CocoEast")), "role");
        p.setInvulnerable(true);
        p.getScheduler().runDelayed(this, t -> p.teleportAsync(new org.bukkit.Location(p.getWorld(),
                west ? -1535.5 : 1536.5, -60, 6.5)).thenAccept(ok -> {
            require(ok, "travel");
            p.getScheduler().runDelayed(this, at -> {
                require(regions.add(TickRegionScheduler.getCurrentRegion().id), "same region");
                require(p.hasPermission(Server.BROADCAST_CHANNEL_USERS), "initial permission");
                if (arrivals.incrementAndGet() == 2) Bukkit.getGlobalRegionScheduler().execute(this, this::exercise);
            }, null, 8);
        }), null, 6);
    }

    private void exercise() {
        Bukkit.broadcastMessage("AUD-FIRST");
        Player west = Bukkit.getPlayerExact("CocoWest");
        west.getScheduler().runDelayed(this, deny -> {
            var rule = west.addAttachment(this, Server.BROADCAST_CHANNEL_USERS, false);
            require(!west.hasPermission(Server.BROADCAST_CHANNEL_USERS), "explicit denial");
            Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                Bukkit.broadcastMessage("AUD-SECOND");
                cancel = true;
                try {
                    Bukkit.broadcastMessage("AUD-CANCEL");
                } finally {
                    cancel = false;
                }
                west.getScheduler().runDelayed(this, allow -> {
                    west.removeAttachment(rule);
                    require(west.hasPermission(Server.BROADCAST_CHANNEL_USERS), "restore");
                    Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                        Bukkit.broadcastMessage("AUD-LAST");
                        getLogger().info("AUDIENCE_DONE defaults=" + defaults);
                    });
                }, null, 3);
            });
        }, null, 3);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException("audience " + reason);
    }
}
