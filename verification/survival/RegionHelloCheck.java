package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 仅安装于临时服。内部地区编号用于证明本次实测跨了地区，示例本身只依赖公开接口。 */
public final class RegionHelloCheck extends JavaPlugin implements Listener {
    private final AtomicLong firstRegionId = new AtomicLong(-1);
    private final AtomicInteger completed = new AtomicInteger();
    private final AtomicInteger calls = new AtomicInteger();

    @Override public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.hasWhitelist() && !Bukkit.getOnlineMode()
                && Bukkit.getWorld("cocoheart_trial_region_hello") != null, "wrong server");
        require(Bukkit.getPluginManager().isPluginEnabled("RegionHello"), "not enabled");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("HELLO_READY");
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        boolean west = player.getName().equals("CocoWest");
        require((west || player.getName().equals("CocoEast")) && !player.isOp(), "unexpected role");
        String name = player.getName();
        player.getScheduler().runDelayed(this, start ->
                player.teleportAsync(new Location(player.getWorld(), west ? -1533.5 : 1538.5, -60, 7.5))
                    .thenAccept(ok -> {
                        require(ok, "teleport");
                        require(player.getScheduler().runDelayed(this, task -> exercise(player, west), null, 12)
                                != null, "retired");
                    }).exceptionally(error -> {
                        getLogger().log(java.util.logging.Level.SEVERE, "HELLO_FAILED " + name, error);
                        return null;
                    }), null, 6);
    }

    private void exercise(Player player, boolean west) {
        require(Bukkit.isOwnedByCurrentRegion(player), "wrong thread");
        long region = TickRegionScheduler.getCurrentRegion().id;
        require(firstRegionId.compareAndExchange(-1, region) != region, "same region");
        require(player.hasPermission("regionhello.use"), "default permission");
        // 两边先用普通角色的默认权限。东侧在任务执行前撤权，再发一条本来就无权的命令。
        require(player.performCommand("regionhello"), "default command");
        calls.incrementAndGet();
        var denial = west ? null : player.addAttachment(this, "regionhello.use", false);
        if (!west) {
            require(denial != null && !player.hasPermission("regionhello.use"), "revoke");
            require(player.performCommand("regionhello"), "denied command");
            calls.incrementAndGet();
        }
        player.getScheduler().runDelayed(this, finish -> {
            if (denial != null) player.removeAttachment(denial);
            if (completed.incrementAndGet() == 2) {
                require(calls.get() == 3, "count");
                getLogger().info("HELLO_DONE regions=2 calls=3");
            }
        }, null, 12);
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalStateException(message);
    }
}
