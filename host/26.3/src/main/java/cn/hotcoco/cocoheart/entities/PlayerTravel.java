package cn.hotcoco.cocoheart.entities;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.jspecify.annotations.Nullable;

public final class PlayerTravel {
    // 事件同步回调期间，禁止同一角色再次进入自己的传送事件。其他角色仍可独立处理。
    private static final ThreadLocal<Set<ServerPlayer>> IN_EVENT =
            ThreadLocal.withInitial(() -> Collections.newSetFromMap(new IdentityHashMap<>()));

    private PlayerTravel() {}

    /** 只在玩家所属地区调用。取消或回调中玩家离开后，不能再按旧请求移动。 */
    public static @Nullable Location review(ServerPlayer player, Location requested, TeleportCause cause) {
        var traveler = player.getBukkitEntity();
        if (!Bukkit.isOwnedByCurrentRegion(traveler) || !traveler.isConnected() || !traveler.isValid()
                || player.isPassenger() || player.isSleeping()) return null;
        var active = IN_EVENT.get();
        if (!active.add(player)) return null;
        try {
            var origin = traveler.getLocation();
            var event = new PlayerTeleportEvent(traveler, origin.clone(), requested.clone(), cause);
            if (!event.callEvent() || !Bukkit.isOwnedByCurrentRegion(traveler) || !traveler.isConnected()
                    || !traveler.isValid() || traveler.getHandle() != player
                    || !origin.equals(traveler.getLocation())) return null;
            var changed = event.getTo();
            if (changed == null || !changed.isWorldLoaded() || !(changed.getWorld() instanceof CraftWorld world)
                    || Bukkit.getWorld(world.getUID()) != world || !Double.isFinite(changed.getX())
                    || !Double.isFinite(changed.getY()) || !Double.isFinite(changed.getZ())
                    || !Float.isFinite(changed.getYaw()) || !Float.isFinite(changed.getPitch())) return null;
            return changed.clone();
        } finally {
            active.remove(player);
            if (active.isEmpty()) IN_EVENT.remove();
        }
    }
}
