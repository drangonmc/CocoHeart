package example;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public final class MutableGreeting extends JavaPlugin {
    private String last;

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        last = sender.getName();
        sender.sendMessage(last);
        return true;
    }
}
