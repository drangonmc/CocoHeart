package cn.hotcoco.cocoheart.verify;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 真实重登后在未清空手持物时打开木桶。只操作试验角色和新平原。 */
public final class FullCursorTrial extends JavaPlugin implements Listener {
    private final String phase = System.getProperty("trial.cut");
    private boolean cancel;
    private MenuProvider nested;

    @Override public void onEnable() {
        require(Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist() && !Bukkit.getOnlineMode()
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_fullcursor")
                && List.of("write", "open", "read", "again").contains(phase), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY cursor");
    }

    @EventHandler public void opening(InventoryOpenEvent event) {
        if (cancel) event.setCancelled(true);
        if (nested != null) {
            var next = nested;
            nested = null;
            require(((CraftPlayer) event.getPlayer()).getHandle().openMenu(next).isPresent(), "nested opening");
        }
    }

    @EventHandler public void joined(PlayerJoinEvent event) {
        var player = event.getPlayer();
        require(!player.isOp() && player.getName().equals("CocoTrial"), "wrong actor");
        player.getScheduler().runDelayed(this, task -> {
            try {
                check(((CraftPlayer) player).getHandle());
            } catch (Exception failure) {
                throw new IllegalStateException("full cursor " + phase, failure);
            }
        }, null, 12);
    }

    private void check(ServerPlayer user) throws Exception {
        var world = user.level();
        var bag = user.getInventory();
        if (phase.equals("write")) {
            for (int i = 0; i < 36; i++) bag.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
            user.inventoryMenu.setCarried(new ItemStack(Items.EMERALD, 13));
        }
        require(bag.countItem(Items.COBBLESTONE) == 36 * 64, "changed inventory");
        BlockPos pos = user.blockPosition().east();
        if (!phase.equals("again")) {
            require(user.inventoryMenu.getCarried().is(Items.EMERALD) && user.inventoryMenu.getCarried().getCount() == 13,
                    "missing returned stack");
        }
        if (phase.equals("open") || phase.equals("read")) {
            world.setBlock(pos, Blocks.BARREL.defaultBlockState(), 3);
            var box = (MenuProvider) world.getBlockEntity(pos);
            cancel = true;
            require(user.openMenu(box).isEmpty() && user.inventoryMenu.getCarried().getCount() == 13, "cancelled open");
            cancel = false;
            if (phase.equals("open")) {
                require(user.openMenu(box).isPresent(), "normal open");
            } else {
                world.setBlock(pos.above(), Blocks.BARREL.defaultBlockState(), 3);
                var first = (Container) world.getBlockEntity(pos.above());
                nested = box;
                require(user.openMenu((MenuProvider) first).isEmpty(), "outer window should yield");
                require(user.containerMenu.slots.getFirst().container == box && user.containerMenu.getCarried().getCount() == 13,
                        "lost active nested menu");
                require(first.getViewers().isEmpty() && ((Container) box).getViewers().size() == 1, "duplicate viewer");
                user.containerMenu.clicked(0, 0, ContainerInput.PICKUP, user);
                user.closeContainer();
                require(first.getViewers().isEmpty() && ((Container) box).getViewers().isEmpty(), "viewer left behind");
            }
        }
        boolean stored = phase.equals("read") || phase.equals("again");
        if (stored) {
            var box = (Container) world.getBlockEntity(pos);
            require(box != null && box.getItem(0).is(Items.EMERALD) && box.getItem(0).getCount() == 13
                    && box.countItem(Items.EMERALD) == 13, "contents after deposit");
        }
        user.getBukkitEntity().saveData();
        var file = world.getServer().getPlayerList().playerIo.getPlayerDir().toPath().resolve(user.getStringUUID() + ".dat");
        var saved = NbtIo.readCompressed(file, NbtAccounter.create(16L * 1024 * 1024));
        var cursor = saved.getCompoundOrEmpty("cocoheart:cursor");
        int disk = cursor.getIntOr("count", 0);
        int hand = user.containerMenu.getCarried().getCount();
        int amount = bag.countItem(Items.EMERALD);
        int inactive = user.containerMenu == user.inventoryMenu ? 0 : user.inventoryMenu.getCarried().getCount();
        getLogger().info("CURSOR_STATE " + phase + " active=" + hand + " inactive=" + inactive + " disk=" + disk + " bag=" + amount);
        require(amount == 0 && inactive == 0 && (stored ? disk == 0 && hand == 0
                : disk == 13 && hand == 13 && cursor.getStringOr("id", "").equals("minecraft:emerald")), "cursor lost or copied");
        getLogger().info("TRADE_DONE " + System.getProperty("trial.phase") + " " + phase + " total=13");
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
