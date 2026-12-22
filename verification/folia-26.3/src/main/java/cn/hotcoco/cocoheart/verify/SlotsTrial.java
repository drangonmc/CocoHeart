package cn.hotcoco.cocoheart.verify;

import java.util.List;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 自定义格在数字键取货回调中重建界面，旧容器仍须跟玩家一起存。 */
public final class SlotsTrial extends JavaPlugin implements Listener {
    private final String scenario = System.getProperty("trial.cut");
    private final String phase = System.getProperty("trial.phase");
    private int takeCalls;

    @Override public void onEnable() {
        require(Bukkit.hasWhitelist() && !Bukkit.getOnlineMode() && "127.0.0.1".equals(Bukkit.getIp())
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_slots")
                && List.of("clear", "replace", "sentinel", "normal").contains(scenario)
                && List.of("seed", "write", "read", "again").contains(phase), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY slots");
    }

    @EventHandler public void joined(PlayerJoinEvent event) {
        var actor = event.getPlayer();
        require(!actor.isOp() && actor.getName().equals("CocoTrial"), "actor");
        actor.getScheduler().runDelayed(this, task -> exercise(((CraftPlayer) actor).getHandle()), null, 15);
    }

    private void exercise(ServerPlayer user) {
        var level = user.level();
        var from = user.blockPosition().east();
        var other = from.above();
        if (phase.equals("seed")) {
            level.setBlock(from, Blocks.BARREL.defaultBlockState(), 3);
            level.setBlock(other, Blocks.BARREL.defaultBlockState(), 3);
            ((Container) level.getBlockEntity(from)).setItem(1, new ItemStack(Items.EMERALD, 13));
            ((Container) level.getBlockEntity(other)).setItem(0, new ItemStack(Items.IRON_INGOT, 5));
        }
        var source = (Container) level.getBlockEntity(from);
        var replacement = (Container) level.getBlockEntity(other);
        var bag = user.getInventory();
        if (phase.equals("write")) {
            requireOnlyStack(source, 1, Items.EMERALD, 13);
            requireOnlyStack(replacement, 0, Items.IRON_INGOT, 5);
            require(bag.isEmpty(), "seed");
            take(user, source, replacement);
            user.getBukkitEntity().saveData();
        }
        boolean seed = phase.equals("seed");
        int iron = scenario.equals("sentinel") && phase.equals("write") ? 11 : 5;
        requireOnlyStack(replacement, 0, Items.IRON_INGOT, iron);
        require(user.containerMenu.getCarried().isEmpty(), "extra");
        if (seed) {
            requireOnlyStack(source, 1, Items.EMERALD, 13);
            require(bag.isEmpty(), "seed bag");
        } else {
            require(source.isEmpty(), "source not empty");
            requireOnlyStack(bag, 8, Items.EMERALD, 13);
        }
        getLogger().info("TRADE_DONE " + phase + " source=" + source.countItem(Items.EMERALD)
                + " bag=" + bag.countItem(Items.EMERALD) + " other=" + iron + " takeCalls=" + takeCalls);
    }

    private static void requireOnlyStack(Container storage, int slot, net.minecraft.world.item.Item type, int amount) {
        require(slot < storage.getContainerSize(), "missing slot");
        for (int i = 0; i < storage.getContainerSize(); i++) {
            var stack = storage.getItem(i);
            require(i == slot ? stack.is(type) && stack.getCount() == amount : stack.isEmpty(), "slot " + i);
        }
    }

    private void take(ServerPlayer user, Container box, Container replacement) {
        require(user.openMenu((MenuProvider) box).isPresent(), "open");
        var menu = user.containerMenu;
        var original = List.copyOf(menu.slots);
        var slot = new Slot(box, 1, 0, 0) {
            @Override public void onTake(Player player, ItemStack stack) {
                super.onTake(player, stack);
                takeCalls++;
                if (scenario.equals("clear")) menu.slots.clear();
                if (scenario.equals("replace") || scenario.equals("sentinel")) {
                    // 11 个铁锭只存在于内存。误登记替换桶就会把它们也带到下次开服。
                    if (scenario.equals("sentinel")) replacement.setItem(0, new ItemStack(Items.IRON_INGOT, 11));
                    menu.slots.set(0, new Slot(replacement, 0, 0, 0));
                }
            }
        };
        slot.index = 1;
        menu.slots.set(1, slot);
        try {
            menu.clicked(1, 8, ContainerInput.SWAP, user);
        } finally {
            menu.slots.clear();
            menu.slots.addAll(original);
        }
        require(takeCalls == 1 && box.isEmpty(), "transfer");
        user.closeContainer();
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new IllegalStateException("slot callback: " + label);
    }
}
