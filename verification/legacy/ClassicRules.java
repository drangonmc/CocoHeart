package example;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public final class ClassicRules extends JavaPlugin {
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender.hasPermission("classic.rules")) sender.sendMessage("RULES-".concat(sender.getName()));
        else sender.sendMessage("RULES-DENIED");
        return true;
    }
}
