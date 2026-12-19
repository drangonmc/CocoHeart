package cn.hotcoco.cocoheart.verify;

import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.component.CustomData;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 只核对已存在的旧档，不写入、补齐或清空物品。 */
public final class PlayerReturnProbe extends JavaPlugin implements Listener {
    @Override public void onEnable() {
        require(Bukkit.getWorld("cocoheart_trial_legacy_player") != null && Bukkit.hasWhitelist()
                && !Bukkit.getOnlineMode() && Bukkit.getIp().equals("127.0.0.1"));
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("RETURN_READY");
    }

    @EventHandler public void joined(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        require(player.getName().equals("CocoPlain"));
        player.getScheduler().runDelayed(this, task -> {
            require(Bukkit.isOwnedByCurrentRegion(player) && player.isConnected()
                    && player.getWorld().getName().equals("cocoheart_trial_legacy_player")
                    && player.getItemOnCursor().isEmpty());
            ItemStack expected = new ItemStack(Material.DIAMOND, 17);
            if (Boolean.getBoolean("playerCheck.pockets")) {
                var nms = CraftItemStack.asNMSCopy(expected);
                var tag = new CompoundTag();
                tag.putString("id", "hotcocodaily:calendar");
                tag.putInt("count", 1);
                nms.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
                expected = CraftItemStack.asBukkitCopy(nms);
            }
            verify(player.getInventory(), 7, expected);
            verify(player.getEnderChest(), 17, new ItemStack(Material.GOLD_INGOT, 23));
            getLogger().info("RETURN_OK pack=17 box=23");
        }, null, 8);
    }

    private static void verify(Inventory inventory, int slot, ItemStack expected) {
        for (int i = 0; i < inventory.getSize(); i++) {
            var stack = inventory.getItem(i);
            require(i == slot ? expected.equals(stack) : stack == null || stack.isEmpty());
        }
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("invalid return fixture");
    }
}
