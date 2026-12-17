package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.world.entity.vehicle.boat.AbstractChestBoat;
import net.minecraft.world.inventory.ContainerInput;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Container;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 真实容器和载客运输船。只在临时世界的角色所属地区操作。 */
public final class OwnershipTrial extends JavaPlugin implements Listener {
    private final boolean read = Files.exists(Path.of("read.trial"));
    private String mode;
    private String result = "";

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && "cocoheart_trial_ownership".equals(Bukkit.getWorlds().getFirst().getName()));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        require(p.getName().equals("CocoTrial"));
        p.setInvulnerable(true);
        p.getScheduler().runDelayed(this, task -> {
            if (read) {
                long boats = p.getNearbyEntities(12, 12, 12).stream().filter(e -> e instanceof ChestBoat).count();
                if (p.getVehicle() instanceof ChestBoat boat && !p.getNearbyEntities(12, 12, 12).contains(boat)) boats++;
                getLogger().info("OWN_READ boats=" + boats + " boxes=" + count(p.getInventory(), Material.SHULKER_BOX));
                return;
            }
            var block = p.getLocation().getBlock().getRelative(0, 0, 1);
            block.setType(Material.BARREL, false);
            Inventory box = ((Container) block.getState()).getInventory();
            for (String action : new String[]{"normal", "close", "switch", "deny"}) {
                p.getInventory().clear();
                box.clear();
                mode = action;
                p.openInventory(box);
                p.setItemOnCursor(new ItemStack(Material.EMERALD, 9));
                var user = ((CraftPlayer) p).getHandle();
                var menu = user.containerMenu;
                menu.clicked(-999, 0, ContainerInput.QUICK_CRAFT, user);
                menu.clicked(0, 1, ContainerInput.QUICK_CRAFT, user);
                menu.clicked(1, 1, ContainerInput.QUICK_CRAFT, user);
                menu.clicked(-999, 2, ContainerInput.QUICK_CRAFT, user);
                p.closeInventory();
                getLogger().info("OWN_DRAG " + action + " box=" + count(box, Material.EMERALD)
                        + " bag=" + count(p.getInventory(), Material.EMERALD));
            }
            require(result.equals("normal close switch deny "));
            p.getInventory().clear();
            box.clear();
            var at = p.getLocation();
            var boat = (ChestBoat) p.getWorld().spawnEntity(at, EntityType.OAK_CHEST_BOAT);
            for (int i = 0; i < 27; ++i) boat.getInventory().setItem(i, new ItemStack(Material.SHULKER_BOX));
            require(boat.addPassenger(p));
            p.saveData();
            var player = ((CraftPlayer) p).getHandle();
            var entity = (AbstractChestBoat) ((CraftEntity) boat).getHandle();
            var level = player.level();
            entity.destroy(level, level.damageSources().playerAttack(player));
            require(!boat.isValid() && p.getVehicle() == null);
            for (var nearby : p.getNearbyEntities(8, 8, 8)) {
                if (nearby instanceof Item drop && drop.getItemStack().getType() == Material.SHULKER_BOX) {
                    drop.setPickupDelay(0);
                    ((net.minecraft.world.entity.item.ItemEntity) ((CraftEntity) drop).getHandle()).playerTouch(player);
                }
            }
            require(count(p.getInventory(), Material.SHULKER_BOX) == 27);
            var pos = player.chunkPosition();
            level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(pos.x(), pos.z()).save(false);
            MoonriseRegionFileIO.flush(level);
            getLogger().info("OWN_CUT boxes=27");
        }, null, 9);
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        result += mode + " ";
        var p = event.getWhoClicked();
        if (mode.equals("switch")) p.openInventory(Bukkit.createInventory(null, 9));
        if (mode.equals("deny")) event.setCancelled(true);
        if (mode.equals("close") || mode.equals("deny")) p.closeInventory();
    }

    private static int count(Inventory inventory, Material kind) {
        return inventory.all(kind).values().stream().mapToInt(ItemStack::getAmount).sum();
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("ownership trial");
    }
}
