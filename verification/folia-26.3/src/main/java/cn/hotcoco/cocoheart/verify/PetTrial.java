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
    private enum Action { NATURAL, FOLLOW, CANCEL, SIT, DETACH, BLOCK, INVALID_X, INVALID_YAW, REDIRECT }
    private Player owner;
    private Wolf wolf;
    private Action action;
    private Location start;
    private Location landing;
    private int failures;
    private int events;
    private java.util.UUID retryWolf;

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
                    // 刚传送到新地形时玩家已到，20 格外的狼所在区块可能还不推进实体。
                    var spot = owner.getLocation().add(20, 0, 0);
                    int[] waits = {0};
                    owner.getScheduler().runAtFixedRate(this, check -> {
                        require(++waits[0] <= 300);
                        if (!Bukkit.isOwnedByCurrentRegion(spot) || !spot.isChunkLoaded()
                                || spot.getChunk().getLoadLevel() != org.bukkit.Chunk.LoadLevel.ENTITY_TICKING) return;
                        check.cancel();
                        getLogger().info("PET_SITE_READY checks=" + waits[0]);
                        run(0);
                    }, null, 8, 2);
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
        events++;
        landing = event.getTo().clone();
        switch (action) {
            case REDIRECT -> {
                landing.add(.125, 0, .125);
                event.setTo(landing.clone());
            }
            case INVALID_X -> event.getTo().setX(Double.NaN);
            case INVALID_YAW -> event.getTo().setYaw(Float.NaN);
            case CANCEL -> event.setCancelled(true);
            case SIT -> wolf.setSitting(true);
            case DETACH -> wolf.setOwner(null);
            case BLOCK -> landing.getBlock().setType(Material.STONE);
            default -> { }
        }
    }

    private void run(int index) {
        if (index == Action.values().length || index == Action.INVALID_X.ordinal()
                && !"pet-targets".equals(System.getProperty("cocoheart.regionTrial"))) {
            getLogger().info("WORLD_TRIAL_DONE pet " + (failures == 0 ? "PASS" : "FAIL")
                    + " checks=" + index + " failures=" + failures);
            return;
        }
        action = Action.values()[index];
        landing = null;
        events = 0;
        if (action == Action.INVALID_YAW || action == Action.REDIRECT) {
            require(wolf.isValid() && retryWolf.equals(wolf.getUniqueId()));
        } else {
            start = owner.getLocation().add(20, 0, 0);
            wolf = owner.getWorld().spawn(start, Wolf.class, animal -> {
                animal.setOwner(owner);
                animal.setSitting(false);
                animal.setAI(action == Action.NATURAL);
            });
            if (action == Action.INVALID_X) retryWolf = wolf.getUniqueId();
        }
        if (action != Action.NATURAL) {
            for (int attempt = 0; attempt < 30 && landing == null; attempt++) {
                ((CraftWolf) wolf).getHandle().tryToTeleportToOwner();
            }
        }
        owner.getScheduler().runDelayed(this, task -> {
            require(landing != null && wolf.isValid());
            var location = wolf.getLocation();
            boolean expectedFollow = action == Action.NATURAL || action == Action.FOLLOW || action == Action.REDIRECT;
            boolean near = location.distanceSquared(owner.getLocation()) < 36;
            boolean stayed = location.distanceSquared(start) < 1;
            boolean correct = expectedFollow ? near : stayed;
            if (action == Action.INVALID_X || action == Action.INVALID_YAW) require(events == 1);
            if (action == Action.REDIRECT) require(events == 1 && location.distanceSquared(landing) < .000001);
            if (action == Action.SIT) require(wolf.isSitting());
            if (action == Action.DETACH) require(wolf.getOwner() == null);
            if (!correct) failures++;
            getLogger().info("WORLD_TRIAL " + action + " near=" + near + " stayed=" + stayed + " ok=" + correct);
            if (action != Action.INVALID_X && action != Action.INVALID_YAW) wolf.remove();
            if (action == Action.BLOCK) landing.getBlock().setType(Material.AIR);
            run(index + 1);
        }, null, action == Action.NATURAL ? 60 : 5);
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("pet trial incomplete");
    }
}
