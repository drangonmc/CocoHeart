package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 真正发命令、看两个客户端各自收到的回复。拒绝样本也必须由服务器确认没有启用。 */
public final class CompatibilityTrial extends JavaPlugin implements Listener {
    private static final List<String> EXPECTED = List.of("ClassicRules", "ClassicPing", "ClassicLevel", "PaperWelcome");
    private final AtomicLong firstRegion = new AtomicLong(-1);
    private final AtomicInteger completed = new AtomicInteger();
    private World world;
    private volatile boolean active;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_compatibility"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            List<String> loaded = new ArrayList<>();
            for (String name : EXPECTED) {
                var plugin = Bukkit.getPluginManager().getPlugin(name);
                if (plugin != null && plugin.isEnabled()) {
                    require(!plugin.getPluginMeta().isFoliaSupported(), "changed declaration");
                    loaded.add(name);
                }
            }
            for (String name : List.of("OldTimer", "SharedCounter", "InventoryGift", "ExplicitNo", "PaperNo",
                    "DifferentFile", "NotChosen", "TwoClasses", "NewerApi")) {
                require(Bukkit.getPluginManager().getPlugin(name) == null, "unexpected plugin " + name);
            }
            active = loaded.equals(EXPECTED);
            getLogger().info("LEGACY_READY count=" + loaded.size() + " active=" + active);
        }, 4);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        boolean west = p.getName().equals("CocoWest");
        require(west || p.getName().equals("CocoEast"), "actor");
        p.getScheduler().runDelayed(this, ignored -> p.teleportAsync(new Location(world, west ? -1533.5 : 1538.5, -60, 7.5))
                .thenAccept(ok -> {
                    require(ok, "arrival");
                    p.getScheduler().runDelayed(this, tick -> {
                        long id = TickRegionScheduler.getCurrentRegion().id;
                        require(firstRegion.compareAndExchange(-1, id) != id, "same region");
                        if (active) {
                            var permission = p.addAttachment(this, "classic.rules", west);
                            require(permission != null, "attachment");
                            require(p.performCommand("classicrules"), "rules command");
                            require(p.performCommand("classicping"), "ping command");
                            require(p.performCommand("classiclevel"), "level command");
                            p.removeAttachment(permission);
                        }
                        require(!p.getInventory().contains(Material.APPLE), "unexpected item");
                        if (completed.incrementAndGet() == 2) {
                            getLogger().info("LEGACY_DONE active=" + active + " differentRegions=true unchanged=true");
                        }
                    }, null, 14);
                }), null, 6);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException("legacy trial " + message);
    }
}
