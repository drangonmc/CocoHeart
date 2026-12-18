package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import net.minecraft.world.entity.item.ItemEntity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.plugin.java.JavaPlugin;

/** 方块先正常落盘。拆除后三类物品分别进入背包，另一只箱子由插件保护。 */
public final class BreakageTrial extends JavaPlugin implements Listener {
    private static final Material[] BOX = {Material.CHEST, Material.BARREL, Material.SHULKER_BOX, Material.CHEST};
    private static final Material[] GOODS = {Material.EMERALD, Material.GOLD_INGOT, Material.DIAMOND, Material.QUARTZ};
    private final String phase = System.getProperty("trial.phase");

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && "cocoheart_trial_breakage".equals(Bukkit.getWorlds().getFirst().getName()));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void deny(BlockBreakEvent event) {
        if (event.getBlock().getX() == 1543) event.setCancelled(true);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        require("CocoTrial".equals(p.getName()));
        p.setInvulnerable(true);
        if ("seed".equals(phase)) {
            p.getScheduler().runDelayed(this, task -> p.teleportAsync(new Location(p.getWorld(), 1540.5, -60, 8.5))
                    .thenAccept(ok -> { require(ok); inspect(p); }), null, 5);
        } else inspect(p);
    }

    private Block block(Player p, int i) {
        return p.getWorld().getBlockAt(1537 + i * 2, -60, 10);
    }

    private void inspect(Player p) {
        p.getScheduler().runDelayed(this, task -> {
            require(Bukkit.isOwnedByCurrentRegion(p) && p.getLocation().getBlockX() == 1540);
            boolean cut = "cut".equals(phase);
            if ("seed".equals(phase)) {
                p.getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND_PICKAXE));
                for (int i = 0; i < BOX.length; ++i) {
                    Block block = block(p, i);
                    block.setType(BOX[i], false);
                    ((Container) block.getState()).getInventory().setItem(3, new ItemStack(GOODS[i], 7 + i));
                }
            }
            if (cut) {
                for (int i = 0; i < BOX.length; ++i) {
                    require(block(p, i).getType() == BOX[i] && p.breakBlock(block(p, i)) == (i != 3));
                }
                for (var entity : p.getNearbyEntities(9, 7, 9)) {
                    if (entity instanceof Item drop) {
                        drop.setPickupDelay(0);
                        ((ItemEntity) ((CraftEntity) drop).getHandle()).playerTouch(((CraftPlayer) p).getHandle());
                    }
                }
            }
            var line = new StringBuilder();
            for (int i = 0; i < BOX.length; ++i) {
                Block block = block(p, i);
                int source = block.getState() instanceof Container box ? count(box.getInventory(), GOODS[i]) : 0;
                int bag = count(p.getInventory(), GOODS[i]);
                if (i == 2) {
                    for (var stack : p.getInventory().all(Material.SHULKER_BOX).values()) {
                        var meta = (BlockStateMeta) stack.getItemMeta();
                        bag += count(((Container) meta.getBlockState()).getInventory(), GOODS[i]);
                    }
                }
                if (cut) require(i == 3 ? source == 10 && bag == 0 : source == 0 && bag == 7 + i);
                line.append(block.getType()).append('/').append(source).append('/').append(bag).append(' ');
            }
            long loose = p.getNearbyEntities(9, 7, 9).stream().filter(Item.class::isInstance).count();
            if (cut) require(loose == 0);
            getLogger().info("BOUNDARY_ITEMS " + line + "ground=" + loose);
            if (!cut) {
                getLogger().info("BOUNDARY_DONE");
            } else if ("target".equals(System.getProperty("trial.save"))) {
                p.saveData();
                getLogger().info("BOUNDARY_CUT");
            } else {
                var level = ((CraftPlayer) p).getHandle().level();
                level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(96, 0).save(false);
                Bukkit.getAsyncScheduler().runNow(this, job -> {
                    MoonriseRegionFileIO.flush(level);
                    getLogger().info("BOUNDARY_CUT");
                });
            }
        }, null, 12);
    }

    private static int count(Inventory inventory, Material type) {
        return inventory.all(type).values().stream().mapToInt(ItemStack::getAmount).sum();
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("breakage trial");
    }
}
