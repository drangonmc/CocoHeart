package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Orientation;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.type.Crafter;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 用红石驱动四台机器。前两台正常传输，后两台由试验插件取消。 */
public final class DevicesTrial extends JavaPlugin implements Listener {
    private final String phase = System.getProperty("trial.phase");
    private final boolean eject = Boolean.getBoolean("trial.eject");
    private int refused;

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && "cocoheart_trial_devices".equals(Bukkit.getWorlds().getFirst().getName()));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void stopTransfer(InventoryMoveItemEvent event) {
        if (event.getSource().getLocation().getBlockZ() == 14) {
            require(event.getItem().getType() == Material.CARROT);
            event.getSource().setItem(0, new ItemStack(Material.GOLD_INGOT, 9));
        } else if (event.getSource().getLocation().getBlockZ() == 8) {
            refused++;
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void stopCraft(CrafterCraftEvent event) {
        if (event.getBlock().getZ() == 11) {
            refused++;
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        require("CocoTrial".equals(player.getName()));
        player.setInvulnerable(true);
        if ("seed".equals(phase)) {
            player.getScheduler().runDelayed(this, task -> player.teleportAsync(new Location(player.getWorld(), 1549.5, -60, 7.5))
                    .thenAccept(ok -> { require(ok); start(player); }), null, 5);
        } else start(player);
    }

    private Block at(Player p, int row, int offset) {
        return p.getWorld().getBlockAt(1551 + offset, -60, 2 + 3 * row);
    }

    private void start(Player player) {
        player.getScheduler().runDelayed(this, task -> {
            require(Bukkit.isOwnedByCurrentRegion(player) && player.getLocation().getBlockX() == 1549);
            for (int i = 0; i < 4; i++) {
                if ("seed".equals(phase)) {
                    var device = at(player, i, 0);
                    boolean craft = i % 2 != 0;
                    if (!eject || i >= 2) at(player, i, 1).setType(Material.BARREL, false);
                    var data = (craft ? Material.CRAFTER : Material.DROPPER).createBlockData();
                    if (data instanceof Crafter crafter) crafter.setOrientation(Orientation.EAST_UP);
                    else ((Directional) data).setFacing(BlockFace.EAST);
                    device.setBlockData(data, false);
                    inventory(device).setItem(0, new ItemStack(craft ? Material.OAK_LOG : Material.CARROT, 3));
                } else if ("cut".equals(phase)) at(player, i, -1).setType(Material.REDSTONE_BLOCK);
            }
            if ("seed".equals(phase)) {
                at(player, 4, 1).setType(Material.BARREL, false);
                var data = (Directional) Material.DROPPER.createBlockData();
                data.setFacing(BlockFace.EAST);
                at(player, 4, 0).setBlockData(data, false);
                inventory(at(player, 4, 0)).setItem(0, new ItemStack(Material.CARROT, 3));
            } else if ("cut".equals(phase)) at(player, 4, -1).setType(Material.REDSTONE_BLOCK);
            player.getScheduler().runDelayed(this, follow -> inspect(player), null, 16);
        }, null, 10);
    }

    private static org.bukkit.inventory.Inventory inventory(Block block) {
        return ((Container) block.getState()).getInventory();
    }

    private static int amount(Block block, Material expected) {
        var inv = inventory(block);
        var first = inv.getItem(0);
        for (int slot = 1; slot < inv.getSize(); ++slot) require(inv.getItem(slot) == null);
        if (first == null) return 0;
        require(first.getType() == expected);
        return first.getAmount();
    }

    private int onGround(Player p, Material type) {
        return p.getNearbyEntities(15, 7, 12).stream().filter(Item.class::isInstance).map(Item.class::cast)
                .filter(drop -> drop.getItemStack().getType() == type && (drop.getLocation().getBlockX() >> 4) == 97)
                .mapToInt(drop -> drop.getItemStack().getAmount()).sum();
    }

    private void inspect(Player p) {
        boolean cut = "cut".equals(phase);
        if (cut) at(p, 4, -1).setType(Material.AIR);
        if (!"seed".equals(phase)) {
            require(amount(at(p, 4, 0), Material.GOLD_INGOT) == 9 && inventory(at(p, 4, 1)).isEmpty());
            getLogger().info("DEVICE_REPLACEMENT sourceGold=9 destinationEmpty=true");
        }
        var result = new StringBuilder();
        for (int i = 0; i < 4; ++i) {
            if (cut) at(p, i, -1).setType(Material.AIR);
            boolean craft = i % 2 != 0;
            int left = amount(at(p, i, 0), craft ? Material.OAK_LOG : Material.CARROT);
            Material output = craft ? Material.OAK_PLANKS : Material.CARROT;
            int received = eject && i < 2 ? onGround(p, output) : amount(at(p, i, 1), output);
            result.append(left).append('/').append(received).append(' ');
        }
        long loose = p.getNearbyEntities(15, 7, 12).stream().filter(Item.class::isInstance).count();
        getLogger().info("BOUNDARY_ITEMS " + result + "ground=" + loose);
        if (phase.equals("again")) {
            for (int row = 0; row < 4; row++) {
                getLogger().info("BOUNDARY_READY " + at(p, row, 0).getBlockData().getAsString());
                at(p, row, -1).setType(Material.REDSTONE_BLOCK);
            }
            p.getScheduler().runDelayed(this, task -> {
                var second = new StringBuilder();
                for (int i = 0; i < 4; ++i) {
                    at(p, i, -1).setType(Material.AIR);
                    boolean craft = i % 2 != 0;
                    var type = craft ? Material.OAK_PLANKS : Material.CARROT;
                    int output = eject && i < 2 ? onGround(p, type) : amount(at(p, i, 1), type);
                    second.append(amount(at(p, i, 0), craft ? Material.OAK_LOG : Material.CARROT))
                            .append('/').append(output).append(' ');
                }
                getLogger().info("BOUNDARY_PULSE " + second.toString().strip());
                getLogger().info("BOUNDARY_DONE");
            }, null, 16);
            return;
        }
        if (!cut) {
            getLogger().info("BOUNDARY_DONE");
            return;
        }
        require(refused == 2 && loose == (eject ? 2 : 0) && "2/1 2/4 3/0 3/0 ".contentEquals(result));
        var level = ((CraftPlayer) p).getHandle().level();
        int chunk = "source".equals(System.getProperty("trial.save")) ? 96 : 97;
        level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(chunk, 0).save(false);
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            MoonriseRegionFileIO.flush(level);
            getLogger().info("BOUNDARY_CUT");
        });
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("device trial");
    }
}
