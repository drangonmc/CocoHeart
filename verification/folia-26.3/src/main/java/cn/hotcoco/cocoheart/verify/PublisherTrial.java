package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 只调用公开插件的实际命令。按当前地区核对位置和每个角色独有的背包内容。 */
public final class PublisherTrial extends JavaPlugin implements Listener {
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger done = new AtomicInteger();
    private World world;
    private Plugin plugin;
    private String kind;
    private Location spawn;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        kind = System.getProperty("cocoheart.sample");
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_publisher")
                && Set.of("MintAutoBroadcast", "TPspawn").contains(kind), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            plugin = Bukkit.getPluginManager().getPlugin(kind);
            require(plugin != null && plugin.isEnabled() && plugin.getPluginMeta().isFoliaSupported(), "native plugin");
            spawn = world.getSpawnLocation();
            var command = Bukkit.getPluginCommand(kind.equals("TPspawn") ? "spawn" : "mintautobroadcast");
            require(command != null && command.getPlugin() == plugin, "command owner");
            getLogger().info("PUBLISH_READY " + kind);
        }, 8);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var actor = event.getPlayer();
        boolean west = actor.getName().equals("CocoWest");
        require(west || actor.getName().equals("CocoEast"), "actor");
        later(actor, 6, () -> {
            actor.getInventory().setItem(6, new ItemStack(west ? Material.EMERALD : Material.DIAMOND, west ? 9 : 7));
            move(actor, west ? -1536 : 1536, () -> {
                require(regions.add(TickRegionScheduler.getCurrentRegion().id), "regions merged");
                if (kind.equals("TPspawn")) spawn(actor, west);
                else notices(actor, west);
            });
        });
    }

    private void later(Player actor, long ticks, Runnable action) {
        actor.getScheduler().runDelayed(this, task -> {
            require(Bukkit.isOwnedByCurrentRegion(actor), "player owner");
            action.run();
        }, null, ticks);
    }

    private void move(Player actor, int x, Runnable after) {
        actor.teleportAsync(new Location(world, x + .5, -60, 1544.5)).thenAccept(ok -> {
            require(ok, "position fixture");
            later(actor, 5, () -> {
                require(actor.getLocation().getBlockX() == x, "fixture position");
                after.run();
            });
        });
    }

    private void spawn(Player actor, boolean west) {
        int x = west ? -1536 : 1536;
        var permission = actor.addAttachment(this, "tpspawn.command.spawn", false);
        actor.performCommand("spawn");
        later(actor, 12, () -> {
            require(actor.getLocation().getBlockX() == x, "denied teleport");
            permission.setPermission("tpspawn.command.spawn", true);
            require(actor.performCommand("spawn"), "spawn command");
            AtomicInteger limit = new AtomicInteger(180);
            actor.getScheduler().runAtFixedRate(this, check -> {
                require(limit.decrementAndGet() > 0, "spawn did not arrive");
                var now = actor.getLocation();
                if (now.getWorld() != spawn.getWorld() || now.distanceSquared(spawn) > 4) return;
                check.cancel();
                move(actor, x, () -> {
                    actor.performCommand("spawn");
                    later(actor, 24, () -> {
                        require(actor.getLocation().getBlockX() == x, "cooldown");
                        actor.removeAttachment(permission);
                        getLogger().info("PUBLISH_SPAWN " + actor.getName() + " denied=true arrived=true cooldown=true");
                        complete(actor, west);
                    });
                });
            }, null, 2, 2);
        });
    }

    private void notices(Player actor, boolean west) {
        if (west) require(actor.performCommand("mintautobroadcast off"), "mute");
        later(actor, 26, () -> {
            actor.sendMessage("CHECK-START");
            later(actor, 60, () -> {
                if (west) require(actor.performCommand("mintautobroadcast on"), "resume");
                actor.sendMessage("CHECK-ON");
                later(actor, 62, () -> {
                    if (ready.incrementAndGet() == 2) {
                        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                            Bukkit.getPluginManager().disablePlugin(plugin);
                            require(!plugin.isEnabled() && HandlerList.getRegisteredListeners(plugin).isEmpty(), "disable");
                            for (String name : Set.of("CocoWest", "CocoEast")) {
                                Player p = Bukkit.getPlayerExact(name);
                                require(p != null, "actor vanished");
                                later(p, 8, () -> {
                                    p.sendMessage("CHECK-STOP");
                                    later(p, 52, () -> complete(p, name.equals("CocoWest")));
                                });
                            }
                        });
                    }
                });
            });
        });
    }

    private void complete(Player actor, boolean west) {
        var slot = actor.getInventory().getItem(6);
        require(slot != null && slot.getType() == (west ? Material.EMERALD : Material.DIAMOND)
                && slot.getAmount() == (west ? 9 : 7), "inventory");
        if (done.incrementAndGet() == 2) getLogger().info("PUBLISH_DONE " + kind + " players=2 regions=2 items=9,7");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException("publisher " + message);
    }
}
