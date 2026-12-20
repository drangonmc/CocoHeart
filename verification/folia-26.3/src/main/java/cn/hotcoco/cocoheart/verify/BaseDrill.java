package cn.hotcoco.cocoheart.verify;

import static cn.hotcoco.cocoheart.verify.BaseMachines.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 单独打包的回环白名单演练。每人用自己的末影箱，物品移动必须由连接发出点击。 */
public final class BaseDrill extends JavaPlugin implements Listener {
    private BaseRound round;

    @Override public void onEnable() {
        BaseRound.isolatedWorld();
        String phase;
        int count;
        try {
            String[] settings = Files.readString(Path.of("base-drill.trial")).strip().split(" ");
            check(settings.length == 2, "plan");
            phase = settings[0];
            count = Integer.parseInt(settings[1]);
        } catch (IOException error) {
            throw new IllegalStateException("missing drill settings", error);
        }
        check(List.of("build", "refill", "verify").contains(phase)
                && List.of(4, 8, 50, 100, 200).contains(count), "stage or count");
        round = new BaseRound(this, phase, count, true);
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("DRILL_READY " + phase + " " + count);
    }

    @EventHandler public void join(PlayerJoinEvent event) { round.join(event); }
    @EventHandler(priority = EventPriority.MONITOR) public void click(InventoryClickEvent event) { round.click(event); }
    @EventHandler public void quit(PlayerQuitEvent event) { round.quit(event); }
}
