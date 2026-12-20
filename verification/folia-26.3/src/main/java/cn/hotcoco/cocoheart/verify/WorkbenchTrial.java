package cn.hotcoco.cocoheart.verify;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.craftbukkit.entity.CraftVillager;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 真实工作站与插件虚拟窗口使用同一套拒绝策略，对照查看、修改与事件撤销。 */
public final class WorkbenchTrial extends JavaPlugin implements Listener {
    private enum Mode { ALLOW, DENY, VIEW, CANCEL, REVOKE, VIRTUAL }
    private Mode mode = Mode.ALLOW;
    private ServerPlayer player;
    private int expectedX;
    private UUID merchant;
    private int opens;
    private int changes;
    private int events;
    private boolean wrong;
    private int checks;
    private final List<String> differences = new ArrayList<>();

    @Override public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.hasWhitelist()
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_workbench"), "isolation");
        var lock = (BoxRule) Bukkit.getPluginManager().getPlugin("CocoHeartBoxRule");
        require(lock != null && lock.isEnabled(), "lock");
        lock.install();
        BoxRule.registerActor(this, (action, entity, x, actor) -> {
            if (!action.equals("OPEN") && !action.equals("CHANGE")) return true;
            wrong |= x != expectedX || !java.util.Objects.equals(merchant, entity)
                    || player == null || !player.getUUID().equals(actor);
            if (action.equals("OPEN")) opens++;
            else changes++;
            return mode != Mode.DENY && mode != Mode.VIRTUAL && !(mode == Mode.VIEW && action.equals("CHANGE"));
        });
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void opened(InventoryOpenEvent event) {
        events++;
        if (mode == Mode.CANCEL) event.setCancelled(true);
        if (mode == Mode.REVOKE) mode = Mode.DENY;
    }

    @EventHandler public void joined(PlayerJoinEvent event) {
        var user = event.getPlayer();
        require(user.getName().equals("CocoTrial"), "actor");
        user.setInvulnerable(true);
        user.getScheduler().runDelayed(this, tick -> user.teleportAsync(new Location(user.getWorld(), 48.5, -60, 7.5))
                .thenAccept(ok -> {
                    require(ok, "travel");
                    user.getScheduler().runDelayed(this, task -> {
                        player = ((CraftPlayer) user).getHandle();
                        test();
                    }, null, 16);
                }), null, 6);
    }

    private void test() {
        var level = player.level();
        var pos = new BlockPos(50, -60, 7);
        expectedX = pos.getX();
        for (Block block : List.of(Blocks.ANVIL, Blocks.CHIPPED_ANVIL, Blocks.DAMAGED_ANVIL,
                Blocks.ENCHANTING_TABLE, Blocks.GRINDSTONE, Blocks.SMITHING_TABLE, Blocks.STONECUTTER,
                Blocks.CARTOGRAPHY_TABLE, Blocks.LOOM, Blocks.CRAFTING_TABLE, Blocks.BEACON, Blocks.BARREL,
                Blocks.FURNACE, Blocks.BLAST_FURNACE, Blocks.SMOKER, Blocks.HOPPER, Blocks.BREWING_STAND,
                Blocks.DISPENSER, Blocks.DROPPER, Blocks.CHEST, Blocks.TRAPPED_CHEST, Blocks.SHULKER_BOX,
                Blocks.CRAFTER)) {
            level.setBlockAndUpdate(pos, block.defaultBlockState());
            String name = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block).getPath();
            MenuProvider provider = level.getBlockState(pos).getMenuProvider(level, pos);
            require(provider != null, "provider " + name);
            for (Mode step : List.of(Mode.DENY, Mode.VIEW, Mode.ALLOW, Mode.CANCEL, Mode.REVOKE)) {
                exercise(name, provider, step);
            }
            if (block == Blocks.ANVIL) {
                holding(provider, false);
                holding(provider, true);
            }
            level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        }
        var villager = level.getWorld().spawn(new Location(level.getWorld(), 50.5, -60, 7.5), Villager.class);
        villager.setAI(false);
        merchant = villager.getUniqueId();
        var handle = ((CraftVillager) villager).getHandle();
        var trades = new SimpleMenuProvider((id, inv, user) -> new MerchantMenu(id, inv, handle), Component.literal("Trial"));
        for (Mode step : List.of(Mode.DENY, Mode.VIEW, Mode.ALLOW, Mode.CANCEL, Mode.REVOKE)) {
            handle.setTradingPlayer(player);
            exercise("merchant", trades, step);
            handle.setTradingPlayer(null);
        }
        merchant = null;
        villager.remove();
        var virtual = new SimpleMenuProvider((id, inv, user) -> new AnvilMenu(id, inv), Component.literal("Virtual"));
        exercise("virtual", virtual, Mode.VIRTUAL);
        getLogger().info("WORLD_TRIAL_DONE workbench " + (differences.isEmpty() ? "PASS" : "FAIL")
                + " checks=" + checks + " differences=" + differences.size());
    }

    private void holding(MenuProvider provider, boolean revoke) {
        mode = Mode.ALLOW;
        var inventory = player.getInventory();
        require(inventory.isEmpty(), "fresh hand");
        inventory.setItem(0, new ItemStack(Items.IRON_INGOT, 3));
        require(player.openMenu(provider).isPresent(), "open for hand");
        var menu = player.containerMenu;
        var slot = menu.slots.stream().filter(s -> s.container == inventory && s.getContainerSlot() == 0)
                .findFirst().orElseThrow();
        menu.clicked(slot.index, 0, ContainerInput.PICKUP, player);
        require(menu.getCarried().is(Items.IRON_INGOT) && menu.getCarried().getCount() == 3 && inventory.isEmpty(),
                "three ingots on cursor");
        mode = revoke ? Mode.VIEW : Mode.ALLOW;
        menu.clicked(0, 0, ContainerInput.PICKUP, player);
        boolean closed = player.containerMenu == player.inventoryMenu;
        boolean inserted = menu.getSlot(0).getItem().is(Items.IRON_INGOT) && menu.getSlot(0).getItem().getCount() == 3;
        if (!closed) player.closeContainer();
        boolean kept = menu.getCarried().isEmpty() && menu.getSlot(0).getItem().isEmpty();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            var stack = inventory.getItem(i);
            kept &= i == 0 ? stack.is(Items.IRON_INGOT) && stack.getCount() == 3 : stack.isEmpty();
        }
        boolean ok = kept && closed == revoke && inserted != revoke;
        if (!ok) differences.add("ingots/" + revoke);
        checks++;
        getLogger().info("WORLD_TRIAL workbench ingots revoke=" + revoke + " closed=" + closed
                + " inserted=" + inserted + " kept=" + kept + " pass=" + ok);
        require(kept, "inventory after close");
        inventory.setItem(0, ItemStack.EMPTY);
    }

    private void exercise(String name, MenuProvider provider, Mode step) {
        if (player.containerMenu != player.inventoryMenu) player.closeContainer();
        mode = step;
        wrong = false;
        events = opens = changes = 0;
        boolean opened = player.openMenu(provider).isPresent();
        boolean virtual = step == Mode.VIRTUAL;
        boolean expected = virtual || step == Mode.ALLOW || step == Mode.VIEW;
        boolean pass = opened == expected && (virtual ? opens == 0 : opens > 0);
        if (step == Mode.CANCEL || step == Mode.REVOKE) pass &= events == 1;
        if (opened && expected) {
            var active = player.containerMenu;
            active.clicked(0, 0, ContainerInput.PICKUP, player);
            pass &= (player.containerMenu == active) == (step != Mode.VIEW);
            pass &= virtual ? changes == 0 : changes > 0;
        }
        if (player.containerMenu != player.inventoryMenu) player.closeContainer();
        pass &= !wrong && player.containerMenu == player.inventoryMenu && player.getInventory().isEmpty()
                && player.inventoryMenu.getCarried().isEmpty();
        if (!pass) differences.add(name + "/" + step);
        checks++;
        getLogger().info("WORLD_TRIAL workbench " + name + " " + step + " opened=" + opened + " opens=" + opens
                + " changes=" + changes + " events=" + events + " wrong=" + wrong + " pass=" + pass);
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalStateException(message);
    }
}
