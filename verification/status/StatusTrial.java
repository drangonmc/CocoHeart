package cn.hotcoco.cocoheart.verify;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.plugin.java.JavaPlugin;

public final class StatusTrial extends JavaPlugin implements Listener {
    private final AtomicInteger ready = new AtomicInteger();
    private PermissionAttachment revoke;

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("status " + reason);
    }

    @Override public void onEnable() {
        check(Bukkit.getIp().equals("127.0.0.1") && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_status"), "fixture");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("STATUS_LISTEN");
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        check(List.of("CocoWest","CocoEast").contains(player.getName()), "name");
        player.setInvulnerable(true);
        player.getScheduler().runDelayed(this, first -> {
            player.setAllowFlight(true);
            player.setFlying(true);
            int x = player.getName().equals("CocoWest") ? 1536 : 8192;
            player.teleportAsync(new Location(player.getWorld(), x + .5, -60, 8.5)).thenAccept(ok -> {
                check(ok, "teleport");
                player.getScheduler().runDelayed(this, after -> {
                    check(!player.hasPermission("cocoheart.status.report") && !player.hasPermission("cocoheart.status.reload"), "admin");
                    check(Bukkit.getPluginCommand("cocostatus").tabComplete(player, "cocostatus", new String[] {""})
                            .equals(List.of("here", "show", "hide")), "suggestions");
                    int count = ready.incrementAndGet();
                    if (count == 2) getLogger().info("STATUS_ONLINE");
                    if (count == 3) getLogger().info("STATUS_REJOIN");
                }, null, 24);
            });
        }, null, 4);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        check(sender instanceof ConsoleCommandSender && args.length == 3, "console");
        String action = args[1], tag = args[2];
        var service = Bukkit.getPluginManager().getPlugin("CocoHeartStatus");
        if (action.equals("stop")) {
            Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                Bukkit.getPluginManager().disablePlugin(service);
                check(!service.isEnabled(), "disabled");
                getLogger().info("STATUS_MARK " + tag);
            });
            return true;
        }
        Player p = Bukkit.getPlayerExact(args[0]);
        check(p != null && p.isConnected(), "session");
        p.getScheduler().run(this, task -> {
            check(Bukkit.isOwnedByCurrentRegion(p), "owner");
            if (action.equals("nether") || action.equals("back")) {
                var world = Bukkit.getWorlds().get(action.equals("back") ? 0 : 1);
                p.teleportAsync(new Location(world, 1536.5, action.equals("back") ? -60 : 120, 8.5)).thenAccept(ok -> {
                    check(ok, "travel");
                    p.getScheduler().runDelayed(this, after -> {
                        check(p.getWorld() == world, "wrong world");
                        getLogger().info("STATUS_MARK " + tag + " " + world.getKey());
                    }, null, 8);
                });
                return;
            }
            if (action.equals("revoke")) {
                revoke = p.addAttachment(this, "cocoheart.status.bar", false);
            } else if (action.equals("allow")) {
                p.removeAttachment(revoke);
            } else {
                check(p.performCommand("cocostatus " + action), "execute " + action);
            }
            getLogger().info("STATUS_MARK " + tag);
        }, null);
        return true;
    }
}
