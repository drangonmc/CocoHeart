package cn.hotcoco.cocoheart.entities;

import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.event.entity.EntityPortalReadyEvent;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.BlockUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.PortalType;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.jspecify.annotations.Nullable;

/** 准备与最终传送事件都在来源地区处理。找门期间不拆乘客，不向目的地区传递活动玩家。 */
public final class PortalReview {
    private PortalReview() {}

    public static boolean needed(Entity root, boolean nether) {
        if (nether && EntityPortalReadyEvent.getHandlerList().getRegisteredListeners().length != 0) return true;
        if (root instanceof ServerPlayer) {
            return PlayerPortalEvent.getHandlerList().getRegisteredListeners().length != 0
                    || PlayerTeleportEvent.getHandlerList().getRegisteredListeners().length != 0;
        }
        if (EntityPortalEvent.getHandlerList().getRegisteredListeners().length != 0) return true;
        if (root.isVehicle() && (PlayerTeleportEvent.getHandlerList().getRegisteredListeners().length != 0
                || PlayerPortalEvent.getHandlerList().getRegisteredListeners().length != 0)) {
            for (var passenger : root.getIndirectPassengers()) if (passenger instanceof ServerPlayer) return true;
        }
        return false;
    }

    private record Rider(Entity traveler, @Nullable Entity vehicle) {}

    // 只接受出发时那片连续的门面。检查边界时不加载新区块，也不借用邻区。
    private record Entrance(BlockState state, BlockUtil.FoundRectangle area) {
        static @Nullable Entrance capture(ServerLevel level, BlockPos pos) {
            if (!TickThread.isTickThreadFor(level, pos)) return null;
            var state = level.getBlockStateIfLoaded(pos);
            if (state == null || !state.is(Blocks.NETHER_PORTAL)) return null;
            var area = BlockUtil.getLargestRectangleAround(pos, state.getValue(NetherPortalBlock.AXIS),
                    PortalShape.MAX_WIDTH, Direction.Axis.Y, PortalShape.MAX_HEIGHT,
                    at -> TickThread.isTickThreadFor(level, at) && level.getBlockStateIfLoaded(at) == state);
            return new Entrance(state, area);
        }

        boolean contains(ServerLevel level, BlockPos start, BlockPos at) {
            if (!TickThread.isTickThreadFor(level, start) || level.getBlockStateIfLoaded(start) != state) return false;
            if (start.equals(at)) return true;
            var axis = state.getValue(NetherPortalBlock.AXIS);
            boolean alongX = axis == Direction.Axis.X;
            if (alongX ? at.getZ() != start.getZ() : at.getX() != start.getX()) return false;
            int column = alongX ? at.getX() - area.minCorner.getX() : at.getZ() - area.minCorner.getZ();
            int row = at.getY() - area.minCorner.getY();
            if (column < 0 || column >= area.axis1Size || row < 0 || row >= area.axis2Size) return false;
            // 即使两格仍在原来的范围内，中间也可能已经熄灭。
            for (var part : BlockPos.betweenClosed(start, at)) {
                if (!TickThread.isTickThreadFor(level, part) || level.getBlockStateIfLoaded(part) != state) return false;
            }
            return true;
        }
    }

    public static final class Trip {
        private final Entity root;
        private final ServerLevel origin;
        private final List<Rider> riders = new ArrayList<>();
        private final BlockPos departure;
        private final @Nullable Entrance entrance;
        private final boolean nether;
        private final TeleportCause cause;

        public Trip(Entity root, boolean nether) {
            this.root = root;
            this.origin = (ServerLevel) root.level();
            this.departure = root.blockPosition();
            this.entrance = nether ? Entrance.capture(origin, departure) : null;
            this.nether = nether;
            this.cause = nether ? TeleportCause.NETHER_PORTAL : TeleportCause.END_PORTAL;
            riders.add(new Rider(root, root.getVehicle()));
            for (var passenger : root.getIndirectPassengers()) riders.add(new Rider(passenger, passenger.getVehicle()));
        }

        public boolean present() {
            if (!TickThread.isTickThreadFor(root) || root.level() != origin || root.isRemoved()
                    || !root.isAlive() || !root.getBukkitEntity().isValid()) return false;
            var at = root.blockPosition();
            if (entrance == null ? !departure.equals(at) : !entrance.contains(origin, departure, at)) return false;
            int count = 1;
            for (var ignored : root.getIndirectPassengers()) count++;
            if (count != riders.size()) return false;
            for (Rider rider : riders) {
                Entity entity = rider.traveler();
                if (!TickThread.isTickThreadFor(entity) || entity.isRemoved() || entity.level() != origin
                        || !entity.isAlive() || entity.getVehicle() != rider.vehicle()
                        || entity.getBukkitEntity().getHandleRaw() != entity) return false;
                if (entity instanceof ServerPlayer player && !player.getBukkitEntity().isConnected()) return false;
            }
            return true;
        }

        public @Nullable Plan request(ServerLevel destination) {
            if (!present()) return null;
            if (nether) {
                var ready = new EntityPortalReadyEvent(root.getBukkitEntity(), destination.getWorld(), PortalType.NETHER);
                if (!ready.callEvent() || !(ready.getTargetWorld() instanceof CraftWorld chosen)
                        || Bukkit.getWorld(chosen.getUID()) != chosen || !present()) return null;
                destination = chosen.getHandle();
            }
            if (!origin.isAllowedToEnterPortal(destination)) return null;
            int search = 0;
            int create = 0;
            Location initial;
            if (nether) {
                search = destination.paperConfig().environment.portalSearchRadius;
                if (origin.paperConfig().environment.portalSearchVanillaDimensionScaling && destination.getTypeKey() == LevelStem.NETHER) {
                    search = (int) (search / destination.dimensionType().coordinateScale());
                }
                create = destination.paperConfig().environment.portalCreateRadius;
                double scale = DimensionType.getTeleportationScale(origin.dimensionType(), destination.dimensionType());
                var pos = destination.getWorldBorder().clampToBounds(root.getX() * scale, root.getY(), root.getZ() * scale);
                initial = new Location(destination.getWorld(), pos.getX(), pos.getY(), pos.getZ());
            } else if (destination.getTypeKey() == LevelStem.END) {
                var at = ServerLevel.END_SPAWN_POINT.below();
                initial = new Location(destination.getWorld(), at.getX() + .5, at.getY(), at.getZ() + .5, 90, root.getXRot());
            } else {
                var at = destination.getRespawnData().pos();
                initial = new Location(destination.getWorld(), at.getX() + .5, at.getY(), at.getZ() + .5, root.getYRot(), root.getXRot());
            }
            Location location = initial.clone();
            boolean allowed = true;
            for (Rider rider : riders) {
                if (rider.traveler() instanceof ServerPlayer player) {
                    var user = player.getBukkitEntity();
                    var event = new PlayerPortalEvent(user, user.getLocation(), location.clone(), cause, search, allowed, create);
                    if (!event.callEvent() || !present() || !valid(event.getTo())) return null;
                    // 乘客不能单独改变整车的落点，也不能替另一人同意创建门。
                    if (player != root && !location.equals(event.getTo())) return null;
                    location = event.getTo().clone();
                    allowed &= event.getCanCreatePortal();
                    search = event.getSearchRadius();
                    create = event.getCreationRadius();
                } else if (rider.traveler() == root) {
                    var entity = root.getBukkitEntity();
                    var event = new EntityPortalEvent(entity, entity.getLocation(), location.clone(), search, allowed, create,
                            nether ? PortalType.NETHER : PortalType.ENDER);
                    if (!event.callEvent() || !present() || !valid(event.getTo())) return null;
                    location = event.getTo().clone();
                    allowed &= event.getCanCreatePortal();
                    search = event.getSearchRadius();
                    create = event.getCreationRadius();
                }
            }
            if (!valid(location) || search < 0 || create < 0 || search > Integer.MAX_VALUE - 32 || create > Integer.MAX_VALUE - 32) {
                return null;
            }
            var world = ((CraftWorld) location.getWorld()).getHandle();
            if (!origin.isAllowedToEnterPortal(world)) return null;
            BlockPos target = world.getWorldBorder().clampToBounds(location.getX(), location.getY(), location.getZ());
            return new Plan(world, target, search, create, allowed, root.getDimensions(root.getPose()),
                    !nether && !location.equals(initial) ? location : null);
        }

        public @Nullable TeleportTransition approve(TeleportTransition resolved) {
            if (!present() || resolved == null) return null;
            var move = PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(root),
                    PositionMoveRotation.of(resolved), resolved.relatives());
            Location to = new Location(resolved.newLevel().getWorld(), move.position().x, move.position().y,
                    move.position().z, move.yRot(), move.xRot());
            if (!valid(to)) return null;
            for (Rider rider : riders) {
                if (!(rider.traveler() instanceof ServerPlayer player)) continue;
                var user = player.getBukkitEntity();
                var event = new PlayerTeleportEvent(user, user.getLocation(), to.clone(), cause);
                if (!event.callEvent() || !present() || !valid(event.getTo())) return null;
                if (!to.equals(event.getTo())) {
                    if (player != root) return null;
                    to = event.getTo().clone();
                    // 事件位置为绝对值，保留原门速度，不再追加玩家原来的朝向。
                    resolved = resolved.withChangedLocation(to).withRelatives(Relative.DELTA);
                }
            }
            return origin.isAllowedToEnterPortal(resolved.newLevel()) ? resolved : null;
        }
    }

    public record Plan(ServerLevel world, BlockPos target, int searchRadius, int createRadius, boolean mayCreate,
                       EntityDimensions dimensions, @Nullable Location changedEnd) {
        public TeleportTransition redirectedEnd() {
            var to = java.util.Objects.requireNonNull(changedEnd);
            return new TeleportTransition(world, new Vec3(to.getX(), to.getY(), to.getZ()), Vec3.ZERO,
                    to.getYaw(), to.getPitch(), Relative.DELTA,
                    TeleportTransition.PLAY_PORTAL_SOUND.then(TeleportTransition.PLACE_PORTAL_TICKET))
                    .withCause(TeleportCause.END_PORTAL);
        }
    }

    private static boolean valid(@Nullable Location to) {
        return to != null && to.isWorldLoaded() && to.getWorld() instanceof CraftWorld world
                && Bukkit.getWorld(world.getUID()) == world && Double.isFinite(to.getX()) && Double.isFinite(to.getY())
                && Double.isFinite(to.getZ()) && Float.isFinite(to.getYaw()) && Float.isFinite(to.getPitch())
                && ServerLevel.isInSpawnableBounds(BlockPos.containing(to.getX(), to.getY(), to.getZ()));
    }
}
