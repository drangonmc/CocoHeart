package cn.hotcoco.cocoheart.example;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** 只使用公开接口。命令发出后即使玩家换了地区，回调也会跟着玩家。 */
public final class RegionHello extends JavaPlugin {
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("请在游戏中执行 /regionhello。");
            return true;
        }
        if (args.length != 0) return false;
        if (!player.hasPermission("regionhello.use")) {
            player.sendMessage(Component.text("没有使用权限。", NamedTextColor.RED));
            return true;
        }
        // 玩家已下线时丢弃这次问候。不要在异步线程读取玩家的可变状态。
        player.getScheduler().run(this, task -> {
            if (!player.hasPermission("regionhello.use")) {
                player.sendMessage(Component.text("权限已变更，问候已取消。", NamedTextColor.RED));
                return;
            }
            if (!Bukkit.isOwnedByCurrentRegion(player)) {
                throw new IllegalStateException("玩家不在当前地区");
            }
            player.sendMessage(Component.text("你好，" + player.getName() + "！", NamedTextColor.GREEN));
        }, null);
        return true;
    }
}
