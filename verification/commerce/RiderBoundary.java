package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.items.ItemHandoffs;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 两名有交易状态的测试角色。另一乘客不持久化时，取消的交接不能换代。 */
public final class RiderBoundary extends JavaPlugin implements Listener {
    private final AtomicInteger ready = new AtomicInteger();
    private Player rider, staying;

    @Override
    public void onEnable() {
        if (!Bukkit.getIp().equals("127.0.0.1") || !Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_trade")
                || !Files.isRegularFile(Path.of("rider-boundary.trial"))) throw new IllegalStateException("isolated only");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY");
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        boolean first = p.getName().equals("CocoWest");
        check(first || p.getName().equals("CocoEast"));
        p.getScheduler().runDelayed(this, job -> p.teleportAsync(new Location(p.getWorld(), 1536.5, -60, first ? 6.5 : 7.5))
                .thenAccept(ok -> {
                    check(ok);
                    p.getScheduler().runDelayed(this, task -> {
                        if (first) rider = p; else staying = p;
                        if (ready.incrementAndGet() == 2) test();
                    }, null, 8);
                }), null, 5);
    }

    private void test() {
        check(Bukkit.isOwnedByCurrentRegion(rider) && Bukkit.isOwnedByCurrentRegion(staying));
        var boat = (CraftEntity) rider.getWorld().spawnEntity(rider.getLocation(), EntityType.OAK_CHEST_BOAT);
        var leaving = ((CraftPlayer) rider).getHandle();
        var other = ((CraftPlayer) staying).getHandle();
        check(leaving.cocoheart$tradeState != null);
        try {
            check(other.startRiding(boat.getHandle(), true, true));
            staying.setPersistent(false);
            check(boat.getHandle().moonrise$hasAnyPlayerPassengers() && !staying.isPersistent());
            var before = leaving.cocoheart$tradeState.copy();
            // 直接调用下船后的交接入口，避免假定原版货船能让两个人正常上船。
            ItemHandoffs.riderChanged(boat.getHandle(), leaving, false);
            boolean unchanged = before.equals(leaving.cocoheart$tradeState);
            getLogger().info("TRADE_DONE rider " + (unchanged ? "unchanged" : "changed"));
        } finally {
            staying.setPersistent(true);
            other.stopRiding();
            boat.remove();
        }
    }

    private static void check(boolean ok) {
        if (!ok) throw new IllegalStateException("rider trial precondition");
    }
}
