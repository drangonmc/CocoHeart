package cn.hotcoco.cocoheart.verify;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.craftbukkit.entity.CraftWolf;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wolf;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 一只狼自由跟随。其余样本只发起一次跟随，隔开选择落点与下一刻实际传送。 */
public final class PetTrial extends JavaPlugin implements Listener {
    private enum Action { NATURAL, FOLLOW, CANCEL, SIT, DETACH, BLOCK }
    private Player owner;
    private Wolf wolf;
    private Action action;
    private Location start;
    private Location landing;
    private int failures;

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_pet"));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        require(owner == null && event.getPlayer().getName().equals("CocoTrial"));
        owner = event.getPlayer();
        owner.getScheduler().runDelayed(this, task -> {
            owner.setInvulnerable(true);
            owner.teleportAsync(new Location(owner.getWorld(), 392.5, -60, 1544.5)).thenAccept(ok -> {
                if (ok) {
                    owner.getScheduler().runDelayed(this, ignored -> run(0), null, 8);
                } else {
                    getLogger().severe("PLAYER_TRIAL_TELEPORT_FAILED");
                }
            });
        }, null, 4);
    }

    @EventHandler
    public void beforeFollow(EntityTeleportEvent event) {
        if (event.getEntity() != wolf || event.getTo() == null) {
            return;
        }
        landing = event.getTo().clone();
        switch (action) {
            case CANCEL -> event.setCancelled(true);
            case SIT -> wolf.setSitting(true);
            case DETACH -> wolf.setOwner(null);
            case BLOCK -> landing.getBlock().setType(Material.STONE);
            default -> { }
        }
    }

    private void run(int index) {
        if (index == Action.values().length) {
            getLogger().info("WORLD_TRIAL_DONE pet " + (failures == 0 ? "PASS" : "FAIL")
                    + " checks=" + index + " failures=" + failures);
            return;
        }
        action = Action.values()[index];
        landing = null;
        start = owner.getLocation().add(20, 0, 0);
        wolf = owner.getWorld().spawn(start, Wolf.class, animal -> {
            animal.setOwner(owner);
            animal.setSitting(false);
            animal.setAI(action == Action.NATURAL);
        });
        if (action != Action.NATURAL) {
            for (int attempt = 0; attempt < 30 && landing == null; attempt++) {
                ((CraftWolf) wolf).getHandle().tryToTeleportToOwner();
            }
        }
        owner.getScheduler().runDelayed(this, task -> {
            require(landing != null && wolf.isValid());
            var location = wolf.getLocation();
            boolean expectedFollow = action == Action.NATURAL || action == Action.FOLLOW;
            boolean near = location.distanceSquared(owner.getLocation()) < 36;
            boolean stayed = location.distanceSquared(start) < 1;
            boolean correct = expectedFollow ? near : stayed;
            if (action == Action.SIT) require(wolf.isSitting());
            if (action == Action.DETACH) require(wolf.getOwner() == null);
            if (!correct) failures++;
            getLogger().info("WORLD_TRIAL " + action + " near=" + near + " stayed=" + stayed + " ok=" + correct);
            wolf.remove();
            if (action == Action.BLOCK) landing.getBlock().setType(Material.AIR);
            run(index + 1);
        }, null, action == Action.NATURAL ? 60 : 5);
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("pet trial incomplete");
    }
}
