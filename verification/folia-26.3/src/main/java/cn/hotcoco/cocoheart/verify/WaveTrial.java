package cn.hotcoco.cocoheart.verify;

import static cn.hotcoco.cocoheart.verify.BaseMachines.check;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 控制台安排每批进出。各地只在自己的地区检查机器和物品。 */
public final class WaveTrial extends JavaPlugin implements Listener {
    private volatile BaseRound current;
    private int players;
    private int number;
    private boolean readback;

    @Override public void onEnable() {
        BaseRound.isolatedWorld();
        try {
            String[] settings = Files.readString(Path.of("waves.trial")).strip().split(" ");
            check(settings.length == 2 && List.of("load", "read").contains(settings[0]), "mode");
            readback = settings[0].equals("read");
            players = Integer.parseInt(settings[1]);
            check(List.of(4, 8, 50, 100, 200).contains(players), "player count");
        } catch (IOException error) {
            throw new IllegalStateException("missing wave settings", error);
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("WAVES_READY " + (readback ? "read" : "load") + " " + players);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender)) return true;
        check(command.getName().equals("cocowave") && args.length == 2 && Bukkit.isGlobalTickThread(), "command");
        if (args[0].equals("leave")) {
            check(current != null && args[1].equals(Integer.toString(number)), "wrong departure");
            current.release();
            getLogger().info("WAVE_RELEASE " + number);
            return true;
        }
        check(args[0].equals("next") && args[1].equals(Integer.toString(number + 1))
                && (current == null || current.empty()) && Bukkit.getOnlinePlayers().isEmpty()
                && (!readback || number == 0), "previous wave unfinished");
        number++;
        String stage = readback ? "verify" : number == 1 ? "build" : number % 2 == 1 ? "store" : "refill";
        current = new BaseRound(this, stage, players, false);
        getLogger().info("WAVE_BEGIN " + number + " " + stage + " " + players);
        return true;
    }

    @EventHandler public void join(PlayerJoinEvent event) { current.join(event); }
    @EventHandler(priority = EventPriority.MONITOR) public void click(InventoryClickEvent event) { current.click(event); }
    @EventHandler public void quit(PlayerQuitEvent event) { current.quit(event); }
}
