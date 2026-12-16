package example;

import net.kyori.adventure.text.Component;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class PaperWelcome extends JavaPlugin implements Listener {
    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void welcome(PlayerJoinEvent event) {
        event.getPlayer().sendMessage(Component.text("WELCOME-".concat(event.getPlayer().getName())));
    }
}
