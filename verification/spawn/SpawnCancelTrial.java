package cn.hotcoco.cocoheart.verify;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 一次被取消的真实回城，立即再试一次，抵达后再试一次。位置和提示分别核对。 */
public final class SpawnCancelTrial extends JavaPlugin implements Listener {
    private final boolean queued = Boolean.getBoolean("trial.queued");
    private final boolean old = Boolean.getBoolean("trial.old");
    private final boolean redirect = Boolean.getBoolean("trial.redirect");
    private Location spawn;
    private Location base;
    private Location other;
    private Player actor;
    private int events;
    private boolean armed;

    private static void check(boolean ok, String label) {
        if (!ok) throw new IllegalStateException("spawn trial " + label);
    }

    @Override public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        check("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.hasWhitelist()
                && world.getName().equals("cocoheart_trial_spawn_cancel"), "fixture");
        var command = Bukkit.getPluginCommand("spawn");
        check(command != null && command.getPlugin().isEnabled() && command.getPlugin().getName().equals("TPspawn")
                && command.getPlugin().getConfig().getDouble("cooldown") == 60, "command");
        spawn = world.getSpawnLocation();
        base = new Location(world, 4096.5, -60, 8.5);
        other = new Location(world, 8192.5, -60, 8.5);
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("SPAWN_CANCEL_READY");
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        check(actor == null && event.getPlayer().getName().equals("CocoWest"), "actor");
        actor = event.getPlayer();
        actor.setInvulnerable(true);
        actor.setAllowFlight(true);
        actor.setFlying(true);
        actor.getInventory().setItem(6, new ItemStack(Material.EMERALD, 9));
        later(6, () -> actor.teleportAsync(base).thenAccept(ok -> {
            check(ok, "to base");
            later(12, this::start);
        }));
    }

    private void later(int delay, Runnable action) {
        actor.getScheduler().runDelayed(this, task -> {
            check(actor.isConnected() && Bukkit.isOwnedByCurrentRegion(actor), "owner");
            for (int i = 0; i < actor.getInventory().getSize(); i++) {
                var stack = actor.getInventory().getItem(i);
                check(i == 6 ? new ItemStack(Material.EMERALD, 9).equals(stack) : stack == null || stack.isEmpty(), "slot");
            }
            action.run();
        }, null, delay);
    }

    @EventHandler public void guard(PlayerTeleportEvent event) {
        if (!armed) return;
        check(event.getPlayer() == actor && Bukkit.isOwnedByCurrentRegion(actor)
                && event.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN
                && event.getTo().distanceSquared(spawn) < 1, "spawn event");
        if (++events == 1) {
            // performCommand 经 Brigadier 排队，直接调用插件命令则在第一个请求返回前执行。
            if (queued) check(actor.performCommand("spawn"), "queued retry");
            if (Boolean.getBoolean("trial.busy")) {
                check(Bukkit.getPluginCommand("spawn").execute(actor, "spawn", new String[0]), "nested request");
            }
            getLogger().info("SPAWN_DURING events=" + events + " atBase=" + (actor.getLocation().distanceSquared(base) < 1));
            if (redirect) event.setTo(other);
            else event.setCancelled(true);
        }
    }

    private void start() {
        check(actor.hasPermission("tpspawn.command.spawn") && !actor.hasPermission("tpspawn.cooldown.bypass"), "permissions");
        check(actor.getLocation().distanceSquared(base) < 1, "base position");
        armed = true;
        check(actor.performCommand("spawn"), "first");
        later(30, () -> {
            var expectedAfterFirst = queued ? spawn : redirect ? other : base;
            getLogger().info("SPAWN_FIRST events=" + events + " position="
                    + (actor.getLocation().distanceSquared(spawn) < 4 ? "spawn" : actor.getLocation().distanceSquared(base) < 1 ? "base" : "other"));
            check(events == (queued ? 2 : 1) && actor.getLocation().distanceSquared(expectedAfterFirst) < 4, "first result");
            check(actor.performCommand("spawn"), "retry");
            later(35, () -> {
                int expected = old || redirect ? 1 : 2;
                Location destination = redirect ? other : old ? base : spawn;
                check(events == expected && actor.getLocation().distanceSquared(destination) < 4, "second result");
                check(actor.performCommand("spawn"), "cooldown");
                later(15, () -> {
                    check(events == expected && actor.getLocation().distanceSquared(destination) < 4, "final result");
                    getLogger().info("SPAWN_CANCEL_DONE events=" + events + " position="
                            + (redirect ? "redirect" : old ? "base" : "spawn") + " slot6=9");
                });
            });
        });
    }
}
