package example;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public final class HiddenCount extends JavaPlugin {
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        sender.sendMessage(Text.line("Count-", 1));
        return true;
    }

    private static final class Text {
        private static int count;

        static String line(String prefix, int number) {
            count += number;
            return prefix + count;
        }
    }
}
