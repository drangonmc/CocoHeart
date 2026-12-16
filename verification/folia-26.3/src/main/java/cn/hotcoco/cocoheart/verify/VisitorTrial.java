package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 从真实命令表确认处理命令的插件，客户端另行核对回复和语言。 */
public final class VisitorTrial extends JavaPlugin implements Listener {
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final AtomicInteger done = new AtomicInteger();
    private World world;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_visitor"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        int x = switch (p.getName()) {
            case "CocoWest" -> -2048;
            case "CocoEast" -> 2048;
            case "CocoOther" -> 0;
            default -> throw new IllegalStateException("unknown actor");
        };
        p.getScheduler().runDelayed(this, tick -> p.teleportAsync(new Location(world, x + .5, -60, 1542.5))
                .thenAccept(ok -> {
                    require(ok, "arrival");
                    p.getScheduler().runDelayed(this, later -> {
                        require(regions.add(TickRegionScheduler.getCurrentRegion().id), "regions merged");
                        String command = System.getProperty("cocoheart.testCommand");
                        String plugin = System.getProperty("cocoheart.testOwner");
                        var declared = Bukkit.getPluginManager().getPlugin(plugin);
                        boolean active = declared != null && declared.isEnabled();
                        if (active) {
                            var entry = Bukkit.getPluginCommand(command);
                            require(entry != null && entry.getPlugin() == declared && !declared.getPluginMeta().isFoliaSupported(),
                                    "wrong command owner or changed declaration");
                            require(p.performCommand(command), "command failed");
                        }
                        getLogger().info("VISITOR_ACTION " + p.getName() + " " + p.locale().getLanguage() + " "
                                + p.getPing() + " " + active);
                        if (done.incrementAndGet() == 3) getLogger().info("VISITOR_DONE " + plugin);
                    }, null, 18);
                }), null, 6);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
