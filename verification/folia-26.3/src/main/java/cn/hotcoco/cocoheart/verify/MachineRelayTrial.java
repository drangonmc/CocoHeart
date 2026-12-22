package cn.hotcoco.cocoheart.verify;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.FrontAndTop;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 两个方块上下相邻。机器刚出货就让玩家取走，只先保存玩家。 */
public final class MachineRelayTrial extends JavaPlugin implements Listener {
    private final String scenario = System.getProperty("trial.cut");
    private final String phase = System.getProperty("trial.phase");

    private int cancelled;

    @Override public void onEnable() {
        require(Bukkit.hasWhitelist() && !Bukkit.getOnlineMode() && "127.0.0.1".equals(Bukkit.getIp())
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_machinerelay")
                && List.of("hopper", "crafter", "cancel").contains(scenario)
                && List.of("seed", "write", "read", "again").contains(phase), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY machines");
    }

    @EventHandler public void joined(PlayerJoinEvent event) {
        var player = event.getPlayer();
        require(!player.isOp() && player.getName().equals("CocoTrial"), "actor");
        player.getScheduler().runDelayed(this, task -> exercise(((CraftPlayer) player).getHandle()), null, 15);
    }

    private void exercise(ServerPlayer user) {
        if (scenario.equals("cancel")) {
            cancelOutput(user);
            return;
        }
        boolean crafting = scenario.equals("crafter");
        var world = user.level();
        var below = user.blockPosition().east();
        var above = below.above();
        var input = crafting ? Items.OAK_LOG : Items.DIAMOND;
        var product = crafting ? Items.OAK_PLANKS : Items.DIAMOND;
        int sourceSlot = crafting ? 0 : 5;
        int initial = crafting ? 2 : 64;
        int outputCount = crafting ? 4 : 1;
        if (phase.equals("seed")) {
            placeMachines(user, below, crafting);
            ((Container) world.getBlockEntity(above)).setItem(sourceSlot, new ItemStack(input, initial));
        }
        var source = (Container) world.getBlockEntity(above);
        var target = (Container) world.getBlockEntity(below);
        if (phase.equals("write")) {
            requireOnlyStack(source, sourceSlot, input, initial);
            require(target.isEmpty() && user.getInventory().isEmpty(), "initial inventory");
            if (crafting) world.getBlockState(above).tick(world, above, world.getRandom());
            else require(HopperBlockEntity.suckInItems(world, (HopperBlockEntity) target), "hopper");
            requireOnlyStack(source, sourceSlot, input, initial - 1);
            requireOnlyStack(target, 0, product, outputCount);
            require(user.openMenu((MenuProvider) target).isPresent(), "open");
            user.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, user);
            user.closeContainer();
            user.getBukkitEntity().saveData();
        }
        int stock = source.countItem(input);
        int taken = user.getInventory().countItem(product);
        requireOnlyStack(source, sourceSlot, input, stock);
        if (phase.equals("seed")) require(user.getInventory().isEmpty(), "seed bag");
        else requireOnlyStack(user.getInventory(), 8, product, outputCount);
        require(target.isEmpty() && user.containerMenu.getCarried().isEmpty(), "leftover items");
        getLogger().info("TRADE_DONE " + phase + " source=" + stock + " target=0 bag=" + taken
                + " equivalent=" + (stock * outputCount + taken));
    }

    private static void placeMachines(ServerPlayer user, BlockPos below, boolean crafting) {
        var world = user.level();
        world.setBlock(below, (crafting ? Blocks.BARREL : Blocks.HOPPER).defaultBlockState(), 3);
        world.setBlock(below.above(), crafting ? Blocks.CRAFTER.defaultBlockState()
                .setValue(BlockStateProperties.ORIENTATION, FrontAndTop.DOWN_NORTH)
                : Blocks.BARREL.defaultBlockState(), 3);
        // 保持漏斗上锁，只显式触发一次原版吸取，避免下次启动又搬一件。
        if (!crafting) world.setBlock(below.south(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
    }

    @EventHandler public void spawning(ItemSpawnEvent event) {
        if (scenario.equals("cancel") && event.getEntity().getItemStack().getType() == org.bukkit.Material.OAK_PLANKS) {
            cancelled += event.getEntity().getItemStack().getAmount();
            event.setCancelled(true);
        }
    }

    // 插件只取消掉落物出现，保留原版已经扣除的用料。
    private void cancelOutput(ServerPlayer user) {
        var world = user.level();
        var pos = user.blockPosition().east();
        if (phase.equals("seed")) {
            world.setBlock(pos, Blocks.CRAFTER.defaultBlockState()
                    .setValue(BlockStateProperties.ORIENTATION, FrontAndTop.UP_NORTH), 3);
            user.getInventory().setItem(8, new ItemStack(Items.OAK_LOG, 2));
        }
        var machine = (Container) world.getBlockEntity(pos);
        if (phase.equals("write")) {
            requireOnlyStack(user.getInventory(), 8, Items.OAK_LOG, 2);
            require(machine.isEmpty() && user.openMenu((MenuProvider) machine).isPresent(), "open crafter");
            user.containerMenu.clicked(0, 8, ContainerInput.SWAP, user);
            user.closeContainer();
            requireOnlyStack(machine, 0, Items.OAK_LOG, 2);
            world.getBlockState(pos).tick(world, pos, world.getRandom());
            require(cancelled == 4, "expected four cancelled planks");
            requireOnlyStack(machine, 0, Items.OAK_LOG, 1);
            user.getBukkitEntity().saveData();
        }
        int left = machine.countItem(Items.OAK_LOG);
        if (phase.equals("seed")) {
            require(machine.isEmpty(), "seed machine");
            requireOnlyStack(user.getInventory(), 8, Items.OAK_LOG, 2);
        } else {
            requireOnlyStack(machine, 0, Items.OAK_LOG, left);
            require(user.getInventory().isEmpty() && user.containerMenu.getCarried().isEmpty(), "empty hands");
        }
        getLogger().info("TRADE_DONE " + phase + " source=" + left + " cancelled=" + cancelled
                + " bag=" + user.getInventory().countItem(Items.OAK_LOG));
    }

    private static void requireOnlyStack(Container storage, int slot, Item item, int amount) {
        require(slot >= 0 && slot < storage.getContainerSize() && amount > 0, "invalid count or slot");
        for (int i = 0; i < storage.getContainerSize(); i++) {
            var stack = storage.getItem(i);
            require(i == slot ? stack.is(item) && stack.getCount() == amount : stack.isEmpty(), "slot " + i);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
