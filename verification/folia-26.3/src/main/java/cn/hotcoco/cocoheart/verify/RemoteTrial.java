package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftWolf;
import org.bukkit.entity.Player;
import org.bukkit.entity.Wolf;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 主人先离开，原地的狼再发起正常跟随传送。两端都保持加载。 */
public final class RemoteTrial extends JavaPlugin implements Listener {
    private final AtomicInteger attempts = new AtomicInteger();
    private World world;
    private volatile UUID pet;
    private enum Action { INVALID_X, INVALID_Y, INVALID_Z, INVALID_YAW, INVALID_PITCH, CANCEL, SIT, BLOCK, FOLLOW }
    private Action action;
    private volatile Location blocked;
    private volatile Location redirected;
    private final boolean checkTargets = "remote-targets".equals(System.getProperty("cocoheart.regionTrial"));
    private Player player;
    private long source;
    private long destination;
    private boolean observedArrival;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_remote"));
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            world.setChunkForceLoaded(-40, 96, true);
            world.setChunkForceLoaded(40, 96, true);
        }, 3);
    }

    @EventHandler
    public void onTeleport(EntityTeleportEvent event) {
        if (!event.getEntity().getUniqueId().equals(pet)) return;
        attempts.incrementAndGet();
        require(TickRegionScheduler.getCurrentRegion().id == source);
        switch (action) {
            case CANCEL -> event.setCancelled(true);
            case SIT -> ((Wolf) event.getEntity()).setSitting(true);
            case INVALID_X -> event.getTo().setX(Double.NaN);
            case INVALID_Y -> event.getTo().setY(Double.POSITIVE_INFINITY);
            case INVALID_Z -> event.getTo().setZ(Double.NEGATIVE_INFINITY);
            case INVALID_YAW -> event.getTo().setYaw(Float.NaN);
            case INVALID_PITCH -> event.getTo().setPitch(Float.POSITIVE_INFINITY);
            case BLOCK -> {
                var location = event.getTo().clone();
                // 在主人所在地区堵住已经选择的落点，原地不访问远处方块。
                player.getScheduler().run(this, task -> {
                    require(Bukkit.isOwnedByCurrentRegion(location) && location.getBlock().isEmpty());
                    location.getBlock().setType(Material.STONE);
                    blocked = location;
                }, null);
            }
            case FOLLOW -> {
                if (checkTargets) {
                    redirected = event.getTo().clone().add(.125, 0, .125);
                    event.setTo(redirected.clone());
                }
            }
        }
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var owner = event.getPlayer();
        require(!owner.isOp() && Bukkit.hasWhitelist() && !Bukkit.getOnlineMode());
        player = owner;
        require(owner.getName().equals("CocoTrial") && pet == null);
        owner.getScheduler().runDelayed(this, task -> {
            owner.setInvulnerable(true);
            move(owner, -40, () -> prepare(owner));
        }, null, 4);
    }

    private void move(Player player, int x, Runnable arrived) {
        var destination = new Location(world, x * 16 + 8.5, -60, 1544.5);
        player.teleportAsync(destination).thenAccept(ok -> {
            if (ok) {
                player.getScheduler().runDelayed(this, task -> arrived.run(), null, 8);
            } else {
                getLogger().severe("PLAYER_TRIAL_TELEPORT_FAILED");
            }
        });
    }

    private void prepare(Player owner) {
        var wolf = world.spawn(owner.getLocation().add(2, 0, 0), Wolf.class, animal -> {
            animal.setAI(false);
            animal.setOwner(owner);
            animal.setSitting(false);
        });
        pet = wolf.getUniqueId();
        // 已强载不代表实体已经开始推进。等这只狼实际活动后再让主人离开。
        int[] waits = {0};
        wolf.getScheduler().runAtFixedRate(this, check -> {
            require(++waits[0] <= 300);
            if (!wolf.isValid() || wolf.getTicksLived() < 2) return;
            check.cancel();
            source = TickRegionScheduler.getCurrentRegion().id;
            getLogger().info("REMOTE_SITE_READY checks=" + waits[0] + " ticks=" + wolf.getTicksLived());
            owner.getScheduler().run(this, next -> leave(owner, wolf), null);
        }, () -> getLogger().severe("wolf retired before departure"), 1, 2);
    }

    private void leave(Player owner, Wolf wolf) {
        move(owner, 40, () -> {
            destination = TickRegionScheduler.getCurrentRegion().id;
            require(source != destination);
            wolf.getScheduler().run(this, task -> {
                require(TickRegionScheduler.getCurrentRegion().id == source && !Bukkit.isOwnedByCurrentRegion(owner));
                getLogger().info("WORLD_TRIAL source=" + source + " destination=" + destination);
                action = checkTargets ? Action.INVALID_X
                        : "safety".equals(System.getProperty("cocoheart.regionTrial")) ? Action.CANCEL : Action.FOLLOW;
                if ("natural".equals(System.getProperty("cocoheart.regionTrial"))) {
                    wolf.setAI(true);
                    wolf.getScheduler().runAtFixedRate(this, watch -> {
                        if (Bukkit.isOwnedByCurrentRegion(owner) && TickRegionScheduler.getCurrentRegion().id == destination
                                && wolf.getLocation().distanceSquared(owner.getLocation()) < 36) {
                            observedArrival = true;
                            getLogger().info("WORLD_TRIAL observed arrival distance=" + wolf.getLocation().distance(owner.getLocation()));
                            watch.cancel();
                        }
                    }, null, 1, 1);
                    observe(wolf, -1, 180);
                    return;
                }
                request(wolf, 0);
            }, () -> getLogger().severe("wolf disappeared at source"));
        });
    }

    private void request(Wolf wolf, int retries) {
        for (int i = 0; i < 30 && attempts.get() == 0; i++) {
            ((CraftWolf) wolf).getHandle().tryToTeleportToOwner();
        }
        observe(wolf, retries, 24);
    }

    private void observe(Wolf wolf, int retries, long delay) {
        wolf.getScheduler().runDelayed(this, task -> {
            // 十次随机选点也可能全落空。尚未产生事件才允许新一轮，已取消的事件不得重试。
            if (retries >= 0 && attempts.get() == 0 && retries < 3 && TickRegionScheduler.getCurrentRegion().id == source) {
                request(wolf, retries + 1);
                return;
            }
            boolean atDestination = Bukkit.isOwnedByCurrentRegion(player)
                    && TickRegionScheduler.getCurrentRegion().id == destination;
            // 自由行动的狼抵达后还会走动。必须实际观察到靠近，结束时还在目的地区。
            boolean arrived = atDestination && (retries < 0 ? observedArrival
                    : wolf.getLocation().distanceSquared(player.getLocation()) < 36);
            boolean correct = wolf.isValid() && pet.equals(wolf.getUniqueId())
                    && player.equals(wolf.getOwner()) && attempts.get() == 1;
            if (retries < 0) {
                getLogger().info("WORLD_TRIAL region=" + TickRegionScheduler.getCurrentRegion().id + " arrived=" + observedArrival
                        + " distance=" + (Bukkit.isOwnedByCurrentRegion(player) ? wolf.getLocation().distance(player.getLocation()) : -1));
            }
            if (checkTargets && action == Action.FOLLOW) {
                require(redirected != null && wolf.getLocation().distanceSquared(redirected) < .000001);
                getLogger().info("WORLD_TRIAL REDIRECT exact=true events=" + attempts.get());
            }
            if (action == Action.FOLLOW || !correct) {
                getLogger().info("WORLD_TRIAL_DONE remote " + (correct && arrived && action == Action.FOLLOW ? "PASS" : "FAIL")
                        + " arrived=" + arrived + " events=" + attempts.get());
                return;
            }
            require(TickRegionScheduler.getCurrentRegion().id == source && !atDestination);
            if (action == Action.SIT) {
                require(wolf.isSitting());
                wolf.setSitting(false);
            }
            getLogger().info("WORLD_TRIAL " + action + " stayed=true events=" + attempts.get());
            attempts.set(0);
            action = Action.values()[action.ordinal() + 1];
            if (action == Action.FOLLOW) {
                require(blocked != null);
                player.getScheduler().run(this, ignored -> {
                    require(blocked.getBlock().getType() == Material.STONE);
                    blocked.getBlock().setType(Material.AIR);
                    wolf.getScheduler().run(this, again -> request(wolf, 0), null);
                }, null);
            } else {
                request(wolf, 0);
            }
        }, () -> getLogger().severe("wolf retired"), delay);
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("remote fixture incomplete");
    }
}
