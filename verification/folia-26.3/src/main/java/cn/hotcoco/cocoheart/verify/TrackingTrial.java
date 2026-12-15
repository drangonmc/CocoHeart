package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 在空白场地调用与死亡相同的登记入口，真实合并，确认两侧落盘后再过线。 */
public final class TrackingTrial extends JavaPlugin implements Listener {
    @Override
    public void onEnable() {
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_tracking")) {
            throw new IllegalStateException("isolated world required");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var user = event.getPlayer();
        user.getScheduler().runDelayed(this, first -> user.teleportAsync(
                new Location(user.getWorld(), 2044.5, -60, 264.5)).thenAccept(ok -> {
                    if (!ok) throw new IllegalStateException("transfer failed");
                    user.getScheduler().runDelayed(this, next -> {
                        try {
                            var level = ((CraftWorld) user.getWorld()).getHandle();
                            var marked = new ItemEntity(level, 2047, -59, 264, new ItemStack(Items.BRICK, 1));
                            var plain = new ItemEntity(level, 2047, -59, 264, new ItemStack(Items.BRICK, 4));
                            level.addFreshEntity(marked);
                            level.addFreshEntity(plain);
                            var api = Class.forName("cn.hotcoco.cocoheart.items.ItemHandoffs");
                            api.getMethod("death", ServerPlayer.class, List.class)
                                    .invoke(null, ((CraftPlayer) user).getHandle(), List.of(marked));
                            var merge = ItemEntity.class.getDeclaredMethod("tryToMerge", ItemEntity.class);
                            merge.setAccessible(true);
                            merge.invoke(marked, plain);
                            var flag = ItemEntity.class.getField("cocoheart$tracked");
                            if (!flag.getBoolean(plain) || !marked.isRemoved() || plain.getItem().getCount() != 5) {
                                throw new IllegalStateException("merge did not hand over");
                            }
                            plain.setNoGravity(true);
                            plain.setPickUpDelay(10000);
                            user.saveData();
                            var pos = plain.chunkPosition();
                            level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(pos.x(), pos.z()).save(false);
                            var scheduler = plain.getBukkitEntity().getScheduler();
                            Bukkit.getAsyncScheduler().runNow(this, wait -> {
                                MoonriseRegionFileIO.flush(level);
                                scheduler.run(this, ready -> {
                                    try {
                                        for (int i = 0; i < 51; ++i) plain.setPos(i % 2 == 0 ? 2049 : 2047, -59, 264);
                                        boolean released = !flag.getBoolean(plain) && plain.getItem().getCount() == 5;
                                        getLogger().info("WORLD_TRIAL_DONE tracking " + (released ? "PASS" : "FAIL")
                                                + " merged=5 crossings=51 released=" + released);
                                    } catch (IllegalAccessException error) {
                                        throw new IllegalStateException(error);
                                    }
                                }, null);
                            });
                        } catch (ReflectiveOperationException ex) {
                            throw new IllegalStateException(ex);
                        }
                    }, null, 30);
                }), null, 10);
    }
}
