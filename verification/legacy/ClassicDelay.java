package example;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class ClassicDelay extends JavaPlugin {
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (sender instanceof Player player) {
            Bukkit.getScheduler().runTask(this, () -> player.sendMessage("SOON-" + player.getLevel()));
            Bukkit.getScheduler().runTaskLater(this, () -> player.sendMessage("LATER-" + player.getLevel()), 70L);
        }
        return true;
    }
}
