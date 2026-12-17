package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 模拟插件手头还有上次登录的 Player。只在一个本机临时世界操作同一个测试角色。 */
public final class RejoinTrial extends JavaPlugin implements Listener {
    private final AtomicInteger joins = new AtomicInteger();
    private final boolean restart = Files.exists(Path.of("read.trial"));
    private volatile Player previous;
    private volatile long lastRegion;

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.getWorlds().getFirst().getName()
                .equals("cocoheart_trial_rejoin"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player actor = event.getPlayer();
        int n = joins.incrementAndGet();
        require(actor.getName().equals("CocoTrial") && n <= 2, "identity");
        actor.getScheduler().runDelayed(this, task -> {
            require(Bukkit.isOwnedByCurrentRegion(actor), "ownership");
            actor.setInvulnerable(true);
            if (restart) {
                int amount = actor.getLevel();
                verify(actor, amount);
                getLogger().info("REJOIN_READ level=" + amount + " inventory=" + amount + " ender=" + (amount + 1));
            } else if (n == 1) {
                previous = actor;
                write(actor, 11);
                actor.saveData();
                require(level(actor) == 11, "first save");
                getLogger().info("REJOIN_LEAVE");
            } else {
                verify(actor, 17);
                require(previous != actor && previous.getUniqueId().equals(actor.getUniqueId())
                        && previous.isOnline() && !previous.isConnected() && actor.isConnected(), "session contract");
                require(lastRegion == TickRegionScheduler.getCurrentRegion().id, "different region");
                write(actor, 29);
                actor.saveData();
                require(level(actor) == 29, "second save");
                if (!Files.exists(Path.of("global.trial"))) {
                    boolean unchanged = lateSave(actor, previous, "previous");
                    verify(actor, 29);
                    getLogger().info("REJOIN_SAVED onDisk=" + level(actor) + " bothFilesUnchanged=" + unchanged);
                    return;
                }
                // 第二个独立问题。此处故意模拟没有回到玩家地区就保存的旧式定时插件。
                write(actor, 31);
                Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                    require(!Bukkit.isOwnedByCurrentRegion(actor), "global check on player region");
                    boolean protectedFiles = lateSave(actor, actor, "global");
                    actor.getScheduler().run(this, after -> {
                        verify(actor, 31);
                        getLogger().info("REJOIN_SAVED onDisk=" + level(actor) + " bothFilesUnchanged=" + protectedFiles);
                    }, null);
                });
            }
        }, null, 6);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        if (event.getPlayer() != previous) return;
        lastRegion = TickRegionScheduler.getCurrentRegion().id;
        write(previous, 13);
        previous.saveData();
        require(level(previous) == 13, "save in quit event");
        write(previous, 17);
        getLogger().info("REJOIN_QUIT saved=13 final=17");
    }

    private boolean lateSave(Player current, Player request, String label) {
        try {
            Path main = path(current);
            Path backup = main.resolveSibling(main.getFileName() + "_old");
            byte[] saved = Files.readAllBytes(main);
            byte[] old = Files.readAllBytes(backup);
            try {
                request.saveData();
            } catch (IllegalStateException rejected) {
                if (!rejected.getMessage().startsWith("CocoHeart:")) throw rejected;
                getLogger().info("REJOIN_REJECTED " + label);
            }
            return Arrays.equals(saved, Files.readAllBytes(main)) && Arrays.equals(old, Files.readAllBytes(backup));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(Player actor, int amount) {
        actor.setLevel(amount);
        actor.getInventory().setItem(7, new ItemStack(Material.EMERALD, amount));
        actor.getEnderChest().setItem(9, new ItemStack(Material.DIAMOND, amount + 1));
    }

    private static void verify(Player actor, int amount) {
        var bag = actor.getInventory();
        var chest = actor.getEnderChest();
        require(actor.getLevel() == amount && new ItemStack(Material.EMERALD, amount).equals(bag.getItem(7))
                && new ItemStack(Material.DIAMOND, amount + 1).equals(chest.getItem(9))
                && bag.all(Material.EMERALD).size() == 1 && chest.all(Material.DIAMOND).size() == 1
                && bag.all(Material.DIAMOND).isEmpty() && chest.all(Material.EMERALD).isEmpty(), "item placement");
    }

    private static Path path(Player actor) {
        return MinecraftServer.getServer().getPlayerList().playerIo.getPlayerDir().toPath()
                .resolve(actor.getUniqueId() + ".dat");
    }

    private static int level(Player actor) {
        try {
            return NbtIo.readCompressed(path(actor), NbtAccounter.unlimitedHeap()).getIntOr("XpLevel", -1);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("rejoin " + message);
    }
}
