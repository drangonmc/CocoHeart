package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 只用于本机一次性世界。固定测试角色跨区后验证自动保存和重新登录。 */
public final class PlayerSaveTrial extends JavaPlugin implements Listener {
    private final AtomicBoolean joined = new AtomicBoolean();
    private String phase;

    @Override
    public void onEnable() {
        phase = System.getProperty("cocoheart.playerTrial", "");
        require(phase.equals("write") || phase.equals("read"), "missing trial phase");
        require(Bukkit.getIp().equals("127.0.0.1") && Bukkit.getWorlds().getFirst().getName()
                .equals("cocoheart_trial_player"), "not a local trial");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        require(player.getName().equals("CocoTrial") && joined.compareAndSet(false, true), "unexpected player");
        player.getScheduler().runDelayed(this, task -> {
            if (phase.equals("read")) {
                verifyPlayer(player);
                getLogger().info("PLAYER_TRIAL_READ_OK");
                return;
            }
            long origin = TickRegionScheduler.getCurrentRegion().id;
            player.setAllowFlight(true);
            player.setFlying(true);
            var destination = new Location(player.getWorld(), 2048.5, 81, -2048.5);
            player.teleportAsync(destination).thenAccept(success -> {
                if (success) {
                    player.getScheduler().runDelayed(this, ignored -> write(player, origin), null, 5);
                } else {
                    getLogger().severe("PLAYER_TRIAL_TELEPORT_FAILED");
                }
            });
        }, null, 5);
    }

    private void write(Player player, long origin) {
        long owner = TickRegionScheduler.getCurrentRegion().id;
        require(owner != origin, "no ownership change");
        var list = MinecraftServer.getServer().getPlayerList();
        var handle = ((CraftPlayer) player).getHandle();
        Path dir = list.playerIo.getPlayerDir().toPath();
        Path primary = dir.resolve(player.getUniqueId() + ".dat");
        Path backup = dir.resolve(player.getUniqueId() + ".dat_old");
        player.setLevel(7);
        list.saveAll(-1);
        require(level(primary) == 7, "initial save failed");
        long confirmed = handle.lastSave;

        player.getInventory().setItem(7, new ItemStack(Material.EMERALD, 23));
        player.getEnderChest().setItem(9, new ItemStack(Material.DIAMOND, 11));
        player.setLevel(29);
        // 只占用本次新角色尚不存在的备份位置，绝不改写已经存在的目录或文件。
        try {
            Files.createDirectory(backup);
            Path marker = Files.createFile(backup.resolve("keep"));
            try {
                list.saveAll(-1);
                long leftovers;
                try (var files = Files.list(dir)) {
                    leftovers = files.filter(p -> !p.equals(primary) && !p.equals(backup)).count();
                }
                boolean advanced = handle.lastSave != confirmed;
                getLogger().info("PLAYER_TRIAL_FAULT origin=" + origin + " owner=" + owner
                        + " advanced=" + advanced + " oldLevel=" + level(primary) + " leftovers=" + leftovers);
                require(!advanced && level(primary) == 7 && leftovers == 0, "failed save reported success");
            } finally {
                Files.delete(marker);
                Files.delete(backup);
            }
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        // 即使下一次自动保存立刻到期，也应让出本轮名额，不连续冲击故障磁盘。
        list.saveAll(0);
        require(handle.lastSave == confirmed && level(primary) == 7, "retried without a delay");
        long waitingSince = System.nanoTime();
        // 正常周期为十分钟。只等重试通道，不手工补存。首次成功后检查新旧两代。
        player.getScheduler().runAtFixedRate(this, task -> {
            if (handle.lastSave == confirmed) {
                return;
            }
            task.cancel();
            require(level(primary) == 29 && level(backup) == 7, "unexpected file generations");
            verifyPlayer(player);
            long elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - waitingSince);
            require(elapsed >= 1000 && elapsed < 15000, "retry outside expected window");
            getLogger().info("PLAYER_TRIAL_RETRY_OK elapsedMs=" + elapsed);
        }, null, 1, 1);
    }

    private static int level(Path path) {
        try {
            return NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()).getIntOr("XpLevel", -1);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static void verifyPlayer(Player player) {
        var location = player.getLocation();
        require(location.getBlockX() == 2048 && location.getBlockZ() == -2049, "wrong position");
        require(player.getLevel() == 29, "wrong level");
        var inventory = player.getInventory();
        var chest = player.getEnderChest();
        require(new ItemStack(Material.EMERALD, 23).equals(inventory.getItem(7)), "wrong inventory slot");
        require(new ItemStack(Material.DIAMOND, 11).equals(chest.getItem(9)), "wrong ender chest slot");
        require(inventory.all(Material.EMERALD).size() == 1 && chest.all(Material.DIAMOND).size() == 1
                        && inventory.all(Material.DIAMOND).isEmpty() && chest.all(Material.EMERALD).isEmpty(),
                "duplicate items");
    }

    private static void require(boolean value, String message) {
        if (!value) {
            throw new IllegalStateException(message);
        }
    }
}
