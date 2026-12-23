package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.entities.PortalReview;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 用两个朝向核对门体，随后观察一次真实的插件回调、跨维申请和到达。 */
public final class GatewalkTrial extends JavaPlugin implements Listener {
    private volatile java.util.UUID animal;
    private final java.util.concurrent.atomic.AtomicInteger events = new java.util.concurrent.atomic.AtomicInteger();
    private final java.util.concurrent.atomic.AtomicInteger arrived = new java.util.concurrent.atomic.AtomicInteger();
    private final String mode = System.getProperty("trial.cut");
    private volatile BlockPos entrance;
    private boolean accepted;

    @EventHandler public void crossing(org.bukkit.event.entity.EntityPortalEvent event) {
        if (!event.getEntity().getUniqueId().equals(animal)) return;
        if (events.incrementAndGet() != 1) throw new IllegalStateException("duplicate portal event");
        var root = ((CraftEntity) event.getEntity()).getHandle();
        switch (mode) {
            case "move" -> move(root, entrance, Direction.EAST, .55);
            case "return" -> {
                move(root, entrance.south(2), Direction.EAST, 0);
                move(root, entrance, Direction.EAST, .45);
            }
            case "leave" -> move(root, entrance.south(2), Direction.EAST, 0);
            case "swap" -> move(root, entrance.east(5), Direction.EAST, 0);
            case "cancel" -> event.setCancelled(true);
            case "stay" -> { }
            default -> throw new IllegalStateException("unknown portal mode");
        }
    }

    @EventHandler public void arrived(com.destroystokyo.paper.event.entity.EntityAddToWorldEvent event) {
        if (event.getEntity().getUniqueId().equals(animal)
                && event.getWorld().getEnvironment() == org.bukkit.World.Environment.NETHER) {
            arrived.incrementAndGet();
        }
    }

    @Override public void onEnable() {
        if (!Bukkit.hasWhitelist() || Bukkit.getOnlineMode() || !"127.0.0.1".equals(Bukkit.getIp())
                || !Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_gatewalk")) throw new IllegalStateException();
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY gatewalk");
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var actor = event.getPlayer();
        if (!actor.getName().equals("CocoTrial") || actor.isOp()) throw new IllegalStateException("actor");
        actor.getScheduler().runDelayed(this, task -> {
            var user = ((CraftPlayer) actor).getHandle();
            var origin = user.blockPosition().west(6);
            entrance = user.blockPosition().south(4);
            gate(user.level(), entrance, Direction.EAST);
            gate(user.level(), entrance.east(5), Direction.EAST);
            var pig = actor.getWorld().spawn(new Location(actor.getWorld(), entrance.getX() + .95,
                    entrance.getY(), entrance.getZ() + .5), org.bukkit.entity.Pig.class, entity -> entity.setAI(false));
            animal = pig.getUniqueId();
            var root = ((CraftEntity) pig).getHandle();
            root.setPortalCooldown(500);
            accepted = root.netherPortalLogicAsync(entrance);
            getLogger().info("GATE_ENTRY " + mode + " accepted=" + accepted + " events=" + events.get());
            // 先记录真实入口，旧版可在随后门面断言失败前留下申请结果。
            exercise(user.level(), origin, Direction.Axis.X);
            exercise(user.level(), origin.south(6), Direction.Axis.Z);
            actor.getScheduler().runAtFixedRate(this, new java.util.function.Consumer<io.papermc.paper.threadedregions.scheduler.ScheduledTask>() {
                private int polls;

                @Override public void accept(io.papermc.paper.threadedregions.scheduler.ScheduledTask poll) {
                    if (++polls >= 120 || (!accepted && polls >= 8) || (arrived.get() >= 1 && polls >= 10)) {
                        poll.cancel();
                        pig.getScheduler().run(GatewalkTrial.this, task -> finish(pig),
                                () -> getLogger().severe("portal subject retired"));
                    }
                }
            }, null, 5, 5);
        }, null, 10);
    }

    private void finish(org.bukkit.entity.Pig pig) {
        require(Bukkit.isOwnedByCurrentRegion(pig) && pig.isValid() && pig.getUniqueId().equals(animal), "identity");
        var target = accepted ? org.bukkit.World.Environment.NETHER : org.bukkit.World.Environment.NORMAL;
        require(pig.getWorld().getEnvironment() == target, "unexpected world");
        getLogger().info("TRADE_DONE live " + mode + " accepted=" + accepted + " events=" + events.get()
                + " arrived=" + arrived.get() + " world=" + target + " axes=X,Z");
    }

    private static void exercise(ServerLevel level, BlockPos start, Direction.Axis axis) {
        var direction = axis == Direction.Axis.X ? Direction.EAST : Direction.SOUTH;
        var sibling = start.relative(direction);
        var otherGate = start.relative(direction, 5);
        gate(level, start, direction);
        gate(level, otherGate, direction);
        var animal = level.getWorld().spawnEntity(
                new Location(level.getWorld(), start.getX() + .5, start.getY(), start.getZ() + .5), EntityType.PIG);
        var root = ((CraftEntity) animal).getHandle();
        move(root, start, direction, .45);
        var trip = new PortalReview.Trip(root, true);
        var end = new PortalReview.Trip(root, false);
        var broken = new PortalReview.Trip(root, true);
        var changed = new PortalReview.Trip(root, true);
        require(trip.present(), "start");
        move(root, start, direction, .40);
        require(trip.present(), "same block");
        move(root, start, direction, .55);
        require(trip.present(), "cross boundary");
        require(!end.present(), "end portal");
        move(root, sibling.above(), direction, 0);
        require(trip.present(), "next row");
        move(root, otherGate, direction, 0);
        require(!trip.present(), "different gate");
        move(root, start.relative(direction.getClockWise()), direction, 0);
        require(!trip.present(), "out of plane");
        move(root, start, direction, 0);
        require(trip.present(), "back at departure");
        level.setBlock(start, Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS,
                direction.getClockWise().getAxis()), 2);
        require(!changed.present(), "changed axis");
        level.setBlock(start, Blocks.AIR.defaultBlockState(), 2);
        require(!broken.present(), "lost entrance");
        var plain = new PortalReview.Trip(root, true);
        require(plain.present(), "plain start");
        move(root, sibling, direction, 0);
        require(!plain.present(), "plain move");
        animal.remove();
    }

    private static void gate(ServerLevel level, BlockPos start, Direction facing) {
        for (int across = -1; across <= 3; across++) {
            for (int dy = -1; dy <= 3; dy++) {
                var at = start.relative(facing, across).above(dy);
                if (across == -1 || across == 3 || dy == -1 || dy == 3) {
                    level.setBlock(at, Blocks.OBSIDIAN.defaultBlockState(), 2);
                }
            }
        }
        var portal = Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, facing.getAxis());
        for (int across = 0; across < 3; across++) {
            for (int dy = 0; dy < 3; dy++) level.setBlock(start.relative(facing, across).above(dy), portal, 2);
        }
    }

    private static void move(Entity root, BlockPos pos, Direction facing, double step) {
        root.setPos(pos.getX() + .5 + step * facing.getStepX(), pos.getY(), pos.getZ() + .5 + step * facing.getStepZ());
    }

    private static void require(boolean passed, String step) {
        if (!passed) throw new IllegalStateException("portal check failed: " + step);
    }
}
