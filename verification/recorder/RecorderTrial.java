package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

public final class RecorderTrial extends JavaPlugin implements Listener {
    private final AtomicInteger arrivals = new AtomicInteger();

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("recorder fixture");
    }

    @Override public void onEnable() {
        require(Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist() && !Bukkit.getOnlineMode()
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_longrun"));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        boolean west = player.getName().equals("CocoWest");
        require(west || player.getName().equals("CocoEast"));
        player.setInvulnerable(true);
        int slot = west ? 3 : 19;
        var expected = west ? new ItemStack(Material.DIAMOND, 7) : new ItemStack(Material.EMERALD, 17);
        boolean seed = !Files.exists(Path.of("expect-items.trial")) && arrivals.incrementAndGet() <= 2;
        player.getScheduler().runDelayed(this, first -> {
            if (seed) {
                require(player.getInventory().isEmpty());
                player.getInventory().setItem(slot, expected);
                player.saveData();
            }
            for (int i = 0; i < player.getInventory().getSize(); i++) {
                var item = player.getInventory().getItem(i);
                require(i == slot ? expected.equals(item) : item == null || item.isEmpty());
            }
            player.teleportAsync(new Location(player.getWorld(), west ? 1536.5 : 8192.5, -60, 8.5)).thenAccept(ok -> {
                require(ok);
                player.getScheduler().runDelayed(this, second -> {
                    require(Bukkit.isOwnedByCurrentRegion(player) && expected.equals(player.getInventory().getItem(slot)));
                    require(player.getLocation().getBlockX() == (west ? 1536 : 8192));
                    player.openInventory(player.getEnderChest());
                    player.getScheduler().runDelayed(this, after -> {
                        player.closeInventory();
                        getLogger().info("RECORD_ACTOR " + (seed ? "seed" : "read") + " slot=" + slot);
                    }, null, 4);
                }, null, 8);
            });
        }, null, 5);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        require(sender instanceof ConsoleCommandSender && args.length == 0);
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            var recorder = Bukkit.getPluginManager().getPlugin("CocoHeartRecorder");
            require(recorder != null && recorder.isEnabled());
            Bukkit.getPluginManager().disablePlugin(recorder);
            require(!recorder.isEnabled());
            getLogger().info("RECORD_DISABLED");
        });
        return true;
    }
}
