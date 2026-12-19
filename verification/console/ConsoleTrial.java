package cn.hotcoco.cocoheart.verify;

import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 只接受测试控制台的三行输入。用取消、改写和按原文放行三种处理检查启动期间的先后顺序。 */
public final class ConsoleTrial extends JavaPlugin implements Listener {
    private final List<String> commands = List.of("stop", "trial-replace", "stop");
    private int index;

    @Override public void onEnable() {
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !Bukkit.hasWhitelist()
                || !"cocoheart_trial_console".equals(Bukkit.getWorlds().getFirst().getName())) {
            throw new IllegalStateException("isolated console trial required");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void onInput(ServerCommandEvent event) {
        if (!Bukkit.isGlobalTickThread() || !(event.getSender() instanceof ConsoleCommandSender)
                || index >= commands.size() || !commands.get(index).equals(event.getCommand())) {
            throw new IllegalStateException("wrong console source or order");
        }
        switch (++index) {
            case 1 -> event.setCancelled(true);
            case 2 -> event.setCommand("list");
            case 3 -> { }
            default -> throw new IllegalStateException();
        }
        getLogger().info("CONSOLE_STEP " + index);
    }
}
