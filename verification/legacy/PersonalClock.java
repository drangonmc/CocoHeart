package example;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class PersonalClock extends JavaPlugin implements Listener {
    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTaskTimer(this, task -> {
            if (p.getLevel() >= 30) {
                task.cancel();
                if (task.isCancelled()) p.sendMessage(Text.line("STOP-", p.getLevel()));
                return;
            }
            p.sendMessage(Text.line("LIVE-", p.getLevel()));
        }, 4L, 8L);
    }

    private static final class Text {
        static String line(String prefix, int level) {
            return prefix + level;
        }
    }
}
