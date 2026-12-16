package example;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class TwoPart extends JavaPlugin {
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player player) player.sendMessage(Text.line("PAIR-", player.getLevel()));
        return true;
    }

    private static final class Text {
        static String line(String prefix, int number) {
            return prefix + number;
        }
    }
}
