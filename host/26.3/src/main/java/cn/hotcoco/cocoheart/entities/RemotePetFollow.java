package cn.hotcoco.cocoheart.entities;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import ca.spottedleaf.moonrise.common.util.TickThread;
import io.papermc.paper.threadedregions.EntityScheduler;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.pathfinder.PathType;
import net.minecraft.world.level.pathfinder.PathfindingContext;
import net.minecraft.world.level.pathfinder.WalkNodeEvaluator;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.bukkit.craftbukkit.event.CraftEventFactory;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;

/** 宠物与主人分属两个地区时，各自只在所属地区处理。任何一步失效，等下次正常跟随。 */
public final class RemotePetFollow {
    private final TamableAnimal pet;
    private final LivingEntity owner;
    private final ServerLevel level;
    private final EntityScheduler petTasks;
    private final EntityScheduler ownerTasks;
    private final AtomicBoolean pending;
    private final AABB shape;
    private final boolean allowLeaves;
    private final List<BlockPos> offsets = new ArrayList<>(10);

    private RemotePetFollow(TamableAnimal pet, LivingEntity owner, boolean allowLeaves, AtomicBoolean pending) {
        this.pet = pet;
        this.owner = owner;
        this.level = (ServerLevel) pet.level();
        this.petTasks = pet.getBukkitEntity().taskScheduler;
        this.ownerTasks = owner.getBukkitEntity().taskScheduler;
        this.pending = pending;
        this.shape = pet.getBoundingBox().move(-pet.getX(), -pet.getY(), -pet.getZ());
        this.allowLeaves = allowLeaves;

        // 在宠物这边按原版范围抽取十次，另一端只拿偏移和碰撞箱，不借用宠物做寻路。
        var random = pet.getRandom();
        for (int i = 0; i < 10; i++) {
            int x = random.nextIntBetweenInclusive(-3, 3);
            int z = random.nextIntBetweenInclusive(-3, 3);
            if (Math.abs(x) >= 2 || Math.abs(z) >= 2) {
                offsets.add(new BlockPos(x, random.nextIntBetweenInclusive(-1, 1), z));
            }
        }
    }

    public static void request(TamableAnimal pet, LivingEntity owner, boolean allowLeaves, AtomicBoolean pending) {
        if (!pending.compareAndSet(false, true)) return;
        boolean started = false;
        try {
            var request = new RemotePetFollow(pet, owner, allowLeaves, pending);
            started = request.schedule(request.ownerTasks, request::choose);
        } finally {
            if (!started) pending.set(false);
        }
    }

    // 每一步至多交给下一处一次。实体消失、拒绝排队、回调异常、正常结束都会释放标记。
    private boolean schedule(EntityScheduler tasks, Predicate<Entity> step) {
        return tasks.schedule(current -> {
            boolean continued = false;
            try {
                continued = step.test(current);
            } finally {
                if (!continued) pending.set(false);
            }
        }, retired -> pending.set(false), 1L);
    }

    private boolean ownerReady(Entity current) {
        return current == owner && owner.level() == level && owner.isAlive() && !owner.isSpectator()
                && !owner.isFallFlying();
    }

    private boolean petReady(Entity current) {
        return current == pet && pet.level() == level && pet.isAlive() && pet.getOwner() == owner
                && !pet.isOrderedToSit() && !pet.isPassenger() && !pet.mayBeLeashed();
    }

    private boolean choose(Entity current) {
        if (!ownerReady(current)) return false;
        BlockPos center = owner.blockPosition();
        for (BlockPos offset : offsets) {
            Vec3 position = Vec3.atBottomCenterOf(center.offset(offset));
            if (safe(position)) {
                // 等主人所在地区再推进一次。先排除飞走、换世界和落点失效，再通知插件。
                return schedule(ownerTasks, player -> ownerReady(player)
                        && owner.blockPosition().distSqr(BlockPos.containing(position)) <= 19.0 && safe(position)
                        && schedule(petTasks, entity -> ask(entity, position)));
            }
        }
        return false;
    }

    private boolean safe(Vec3 position) {
        BlockPos feet = BlockPos.containing(position);
        AABB box = shape.move(position);
        if (!TickThread.isTickThreadFor(level, feet, 2) || !level.getWorldBorder().isWithinBounds(box)) return false;
        var floor = level.getBlockStateIfLoaded(feet.below());
        if (floor == null || (!allowLeaves && floor.getBlock() instanceof LeavesBlock)) return false;
        var path = new PathfindingContext(level, feet);
        return WalkNodeEvaluator.getPathTypeStatic(path, feet.mutable()) == PathType.WALKABLE
                && level.noCollision(null, box);
    }

    // 插件可在回调里原地改写落点。不能把无效坐标传给地区调度器或实体传送。
    public static boolean hasFiniteTarget(org.bukkit.Location to) {
        return to != null && to.isWorldLoaded()
                && Double.isFinite(to.getX()) && Double.isFinite(to.getY()) && Double.isFinite(to.getZ())
                && Float.isFinite(to.getYaw()) && Float.isFinite(to.getPitch());
    }

    private boolean ask(Entity current, Vec3 position) {
        if (!petReady(current)) return false;
        var event = CraftEventFactory.callEntityTeleportEvent(pet, position.x, position.y, position.z);
        var to = event.getTo();
        if (event.isCancelled() || !hasFiniteTarget(to) || to.getWorld() != level.getWorld() || !petReady(current)) return false;
        Vec3 target = new Vec3(to.getX(), to.getY(), to.getZ());
        float yaw = to.getYaw();
        float pitch = to.getPitch();
        // 插件处理期间，落点可能被堵上，主人也可能已离开。再次由主人所在地区确认。
        return schedule(ownerTasks, player -> {
            if (!ownerReady(player) || owner.blockPosition().distSqr(BlockPos.containing(target)) > 19.0 || !safe(target)) {
                return false;
            }
            return schedule(petTasks, animal -> {
                if (petReady(animal)) {
                    pet.getNavigation().stop();
                    pet.teleportAsync(level, target, yaw, pitch, Vec3.ZERO,
                            TeleportCause.UNKNOWN, Entity.TELEPORT_FLAG_LOAD_CHUNK, null);
                }
                return false;
            });
        });
    }
}
