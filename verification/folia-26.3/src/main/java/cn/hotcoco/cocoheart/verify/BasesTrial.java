package cn.hotcoco.cocoheart.verify;

import static cn.hotcoco.cocoheart.verify.BaseMachines.check;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 四名角色只看守机器，不参与其他操作。 */
public final class BasesTrial extends JavaPlugin implements Listener {
    private final String stage = System.getProperty("trial.stage", "");
    private final Set<Integer> joined = ConcurrentHashMap.newKeySet();
    private BaseMachines machines;

    @Override public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        check(Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist()
                && world.getName().equals("cocoheart_trial_bases") && List.of("build", "refill", "verify").contains(stage), "fixture");
        machines = new BaseMachines(this, ((CraftWorld) world).getHandle(), stage, "");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("BASE_READY " + stage);
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var actor = event.getPlayer();
        int id = List.of("CocoBase0", "CocoBase1", "CocoBase2", "CocoBase3").indexOf(actor.getName());
        check(id >= 0 && joined.add(id), "actor");
        actor.setInvulnerable(true);
        actor.setAllowFlight(true);
        actor.setFlying(true);
        var point = new Location(actor.getWorld(), (id + 1) * 1536 + 23.5, 94, 1551.5);
        var marker = new ItemStack(Material.EMERALD, 11 + id);
        Runnable start = () -> machines.start(actor, id, () -> actor.getLocation().distanceSquared(point) < 1
                && marker.equals(actor.getInventory().getItem(7)));
        actor.getScheduler().runDelayed(this, task -> {
            if (stage.equals("build")) {
                check(actor.getInventory().isEmpty(), "new inventory");
                actor.getInventory().setItem(7, marker);
                actor.teleportAsync(point).thenAccept(ok -> {
                    check(ok, "teleport");
                    start.run();
                });
            } else start.run();
        }, null, 6);
    }
}
