package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.vehicle.minecart.MinecartChest;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 只用独立空世界。先让两车各自落盘，再检查跨块后同块转运的一次恢复。 */
public final class CartRelayTrial extends JavaPlugin implements Listener {
    private final String scenario = System.getProperty("trial.cut");
    private final String phase = System.getProperty("trial.phase");

    @Override public void onEnable() {
        require(Bukkit.hasWhitelist() && !Bukkit.getOnlineMode() && "127.0.0.1".equals(Bukkit.getIp())
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_cartrelay")
                && List.of("stationary", "source", "target", "confirmed").contains(scenario)
                && List.of("seed", "write", "read", "again").contains(phase), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY relay");
    }

    @EventHandler public void joined(PlayerJoinEvent event) {
        var player = event.getPlayer();
        require(!player.isOp() && player.getName().equals("CocoTrial"), "actor");
        player.getScheduler().runDelayed(this, task -> {
            if (phase.equals("seed")) {
                player.teleportAsync(new Location(player.getWorld(), 24.5, -60, 10.5)).thenAccept(ok -> {
                    require(ok, "location");
                    player.getScheduler().runDelayed(this, later -> exercise(((CraftPlayer) player).getHandle()), null, 10);
                }).exceptionally(error -> {
                    getLogger().log(java.util.logging.Level.SEVERE, "RELAY_FAILED", error);
                    return null;
                });
            } else exercise(((CraftPlayer) player).getHandle());
        }, null, 24);
    }

    private void exercise(ServerPlayer user) {
        var world = user.level().getWorld();
        require(Bukkit.isOwnedByCurrentRegion(world, 0, 0) && Bukkit.isOwnedByCurrentRegion(world, 1, 0)
                && user.blockPosition().getX() == 24, "not at both chunks");
        boolean movingSource = scenario.equals("source") || scenario.equals("confirmed");
        boolean movingHopper = scenario.equals("target");
        if (phase.equals("seed")) {
            var a = world.spawnEntity(new Location(world, movingSource ? 10.5 : 24.5, -59, 8.5), EntityType.CHEST_MINECART);
            var b = world.spawnEntity(new Location(world, movingHopper ? 10.5 : 24.5, -60, 8.5), EntityType.HOPPER_MINECART);
            a.setGravity(false);
            b.setGravity(false);
            ((MinecartChest) ((CraftEntity) a).getHandle()).setItem(5, new ItemStack(Items.DIAMOND, 64));
            ((MinecartHopper) ((CraftEntity) b).getHandle()).setEnabled(false);
        }
        MinecartChest source = null;
        MinecartHopper target = null;
        for (int x : List.of(0, 1)) {
            for (var entity : world.getChunkAt(x, 0).getEntities()) {
                var e = ((CraftEntity) entity).getHandle();
                if (e instanceof MinecartChest c) {
                    require(source == null, "duplicate chest cart");
                    source = c;
                }
                if (e instanceof MinecartHopper h) {
                    require(target == null, "duplicate hopper cart");
                    target = h;
                }
            }
        }
        require(source != null && target != null && !target.isEnabled(), "missing cargo");
        if (phase.equals("write")) {
            require(source.chunkPosition().x() == (movingSource ? 0 : 1)
                    && target.chunkPosition().x() == (movingHopper ? 0 : 1) && source.getItem(5).getCount() == 64
                    && target.isEmpty() && user.getInventory().isEmpty(), "seed storage");
            if (movingSource) source.setPos(24.5, -59, 8.5);
            if (movingHopper) target.setPos(24.5, -60, 8.5);
            if (scenario.equals("confirmed")) {
                var scheduler = user.level().moonrise$getChunkTaskScheduler().chunkHolderManager;
                scheduler.getChunkHolder(0, 0).save(false);
                scheduler.getChunkHolder(1, 0).save(false);
                MoonriseRegionFileIO.flush(user.level());
            }
            require(source.chunkPosition().equals(target.chunkPosition()), "local transfer");
            require(target.suckInItems() && target.getItem(0).is(Items.DIAMOND)
                    && target.getItem(0).getCount() == 1 && source.getItem(5).getCount() == 63, "transfer");
            var level = user.level();
            level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(0, 0).save(false);
            MoonriseRegionFileIO.flush(level);
            require(user.openMenu(target).isPresent(), "open");
            user.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, user);
            user.closeContainer();
            user.getBukkitEntity().saveData();
        }
        int chest = source.countItem(Items.DIAMOND);
        int hopper = target.countItem(Items.DIAMOND);
        int inventory = user.getInventory().countItem(Items.DIAMOND);
        int slot = -1;
        for (int i = 0; i < 36; i++) if (user.getInventory().getItem(i).is(Items.DIAMOND)) slot = i;
        require(target.chunkPosition().x() == (phase.equals("seed") && movingHopper ? 0 : 1), "hopper location");
        require(source.getItem(5).is(Items.DIAMOND) && source.getItem(5).getCount() == chest
                && target.isEmpty() && user.containerMenu.getCarried().isEmpty(), "location");
        getLogger().info("TRADE_DONE " + phase + " cart=" + chest + " hopper=" + hopper
                + " bag=" + inventory + " slot=" + slot + " x=" + source.chunkPosition().x()
                + " total=" + (chest + hopper + inventory));
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("cart relay " + message);
    }
}
