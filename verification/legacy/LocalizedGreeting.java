package example;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class LocalizedGreeting extends JavaPlugin {
    private String chinese;
    private String fallback;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        chinese = getConfig().getString("zh", "欢迎");
        fallback = getConfig().getString("default", "Hello");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender instanceof Player player) {
            String greeting = player.locale().getLanguage().equals("zh") ? chinese : fallback;
            player.sendMessage(greeting + "-" + player.getName());
        }
        return true;
    }
}
