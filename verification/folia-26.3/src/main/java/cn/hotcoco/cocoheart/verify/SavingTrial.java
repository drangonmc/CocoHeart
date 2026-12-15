package cn.hotcoco.cocoheart.verify;

import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 故意占用测试服的后台写入者。地区应能继续推进、传送，释放后必须写入目的地。 */
public final class SavingTrial extends JavaPlugin implements Listener {
    private final CountDownLatch release = new CountDownLatch(1);
    private Path file;

    @Override
    public void onEnable() {
        if (!Bukkit.getIp().equals("127.0.0.1") || !Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_saving")) {
            throw new IllegalStateException("test world required");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        release.countDown();
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        player.getScheduler().runDelayed(this, start -> {
            try {
                var list = MinecraftServer.getServer().getPlayerList();
                var handle = ((CraftPlayer) player).getHandle();
                file = list.playerIo.getPlayerDir().toPath().resolve(player.getUniqueId() + ".dat");
                player.setLevel(7);
                player.saveData();
                var entered = new CountDownLatch(3);
                var submit = Class.forName("cn.hotcoco.cocoheart.storage.PlayerWrites").getMethod("submit", Callable.class);
                for (int i = 0; i < 3; ++i) {
                    submit.invoke(null, (Callable<Boolean>) () -> {
                        entered.countDown();
                        return release.await(45, TimeUnit.SECONDS);
                    });
                }
                if (!entered.await(3, TimeUnit.SECONDS)) throw new IllegalStateException("no workers");
                player.setLevel(11);
                handle.getClass().getField("cocoheart$retrySaveAt").setLong(handle, System.nanoTime() - 1L);
                list.saveAll(0);
                int retry = saved().getIntOr("XpLevel", -1);
                player.setLevel(17);
                player.setAllowFlight(true);
                player.setFlying(true);
                var end = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.THE_END)
                        .findFirst().orElseThrow();
                player.teleportAsync(new Location(end, 32.5, 96, 8.5)).thenAccept(ok -> {
                    if (!ok) throw new IllegalStateException("teleport failed");
                    player.getScheduler().runDelayed(this, arrived -> {
                        int arrival = saved().getIntOr("XpLevel", -1);
                        getLogger().info("SAVING_SAMPLE retry=" + retry + " arrival=" + arrival);
                        release.countDown();
                        verify(player, 0);
                    }, null, 5);
                });
            } catch (ReflectiveOperationException | InterruptedException ex) {
                release.countDown();
                throw new IllegalStateException(ex);
            }
        }, null, 12);
    }

    private void verify(Player player, int elapsed) {
        var data = saved();
        if (data.getIntOr("XpLevel", 0) == 17 && data.toString().contains("minecraft:the_end")) {
            getLogger().info("SAVING_SAMPLE confirmed=17 afterTicks=" + elapsed);
            getLogger().info("FIELD_DONE saving");
        } else if (elapsed > 200) throw new IllegalStateException("missing destination save");
        else player.getScheduler().runDelayed(this, task -> verify(player, elapsed + 2), null, 2);
    }

    private net.minecraft.nbt.CompoundTag saved() {
        try {
            return NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }
}
