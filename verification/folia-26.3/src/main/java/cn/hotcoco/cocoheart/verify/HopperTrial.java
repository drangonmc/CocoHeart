package cn.hotcoco.cocoheart.verify;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 在同一地区的真实箱子、漏斗上只推进一次。记录插件处理前后两个容器的状态。 */
public final class HopperTrial extends JavaPlugin implements Listener {
    private enum Action { NORMAL, CANCEL, REPLACE, EDIT_IN_PLACE, PARTIAL, FULL, RENAME }
    private Action action;
    private int seen;
    private int calls;

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        if (!world.getName().equals("cocoheart_trial_hopper") || !Bukkit.getIp().equals("127.0.0.1")) {
            throw new IllegalStateException("isolated test only");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, ignored -> {
            var level = ((CraftWorld) world).getHandle();
            for (boolean push : new boolean[] {true, false}) {
                for (Action mode : Action.values()) {
                    transfer(level, push, mode);
                }
            }
            measureDoubleChest(level);
            getLogger().info("HOPPER_TRIAL_DONE");
        }, 10);
    }

    @EventHandler
    public void moving(InventoryMoveItemEvent event) {
        if (action == null) return;
        calls++;
        var original = event.getSource().getItem(0);
        seen = original == null ? 0 : original.getAmount();
        switch (action) {
            case CANCEL -> event.setCancelled(true);
            case REPLACE -> event.getSource().setItem(0, new ItemStack(Material.GOLD_INGOT, 3));
            case EDIT_IN_PLACE -> original.setAmount(9);
            case RENAME -> {
                var meta = original.getItemMeta();
                meta.displayName(net.kyori.adventure.text.Component.text("protected"));
                original.setItemMeta(meta);
            }
            default -> {}
        }
    }

    // 只量真实漏斗交接前的登记成本，不把它换算成全服每秒开销。
    private void measureDoubleChest(ServerLevel level) {
        try {
            var api = Class.forName("cn.hotcoco.cocoheart.items.ItemHandoffs");
            var handoff = java.lang.invoke.MethodHandles.publicLookup().findStatic(api, "hopper",
                    java.lang.invoke.MethodType.methodType(void.class, Container.class, Container.class));
            var first = new BlockPos(4, -60, 6);
            var second = first.east();
            var lower = first.below();
            level.setBlock(first, Blocks.CHEST.defaultBlockState(), 2);
            level.setBlock(second, Blocks.CHEST.defaultBlockState(), 2);
            level.setBlock(lower, Blocks.HOPPER.defaultBlockState(), 2);
            Container hopper = (Container) level.getBlockEntity(lower);
            Container chest = new net.minecraft.world.CompoundContainer((Container) level.getBlockEntity(first),
                    (Container) level.getBlockEntity(second));
            var box = new net.minecraft.world.item.ItemStack(Items.SHULKER_BOX);
            var full = java.util.Collections.nCopies(27, new net.minecraft.world.item.ItemStack(Items.DIAMOND, 64));
            box.set(net.minecraft.core.component.DataComponents.CONTAINER,
                    net.minecraft.world.item.component.ItemContainerContents.fromItems(full));
            for (int i = 0; i < 54; ++i) chest.setItem(i, box.copy());
            for (int i = 0; i < 12; ++i) handoff.invokeExact(chest, hopper);
            var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
            long start = System.nanoTime(), allocated = bean.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < 100; ++i) {
                handoff.invokeExact(chest, hopper);
                handoff.invokeExact(hopper, chest);
            }
            long bytes = bean.getCurrentThreadAllocatedBytes() - allocated;
            getLogger().info("DOUBLE_CHEST calls=200 bytes=" + bytes + " nanos=" + (System.nanoTime() - start));
        } catch (ClassNotFoundException vanilla) {
            getLogger().info("DOUBLE_CHEST no CocoHeart hook");
        } catch (Throwable failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void transfer(ServerLevel level, boolean push, Action mode) {
        var position = new BlockPos(2 + mode.ordinal() * 2, push ? 85 : 93, 5);
        var other = push ? position.below() : position.above();
        level.setBlock(position, Blocks.HOPPER.defaultBlockState(), 2);
        level.setBlock(other, Blocks.BARREL.defaultBlockState(), 2);
        var hopper = (HopperBlockEntity) level.getBlockEntity(position);
        var barrel = (Container) level.getBlockEntity(other);
        Container from = push ? hopper : barrel;
        Container to = push ? barrel : hopper;
        from.setItem(0, new net.minecraft.world.item.ItemStack(Items.EMERALD, 17));
        if (mode == Action.PARTIAL || mode == Action.FULL) {
            for (int slot = 0; slot < to.getContainerSize(); ++slot) {
                to.setItem(slot, new net.minecraft.world.item.ItemStack(Items.EMERALD,
                        slot == 0 && mode == Action.PARTIAL ? 63 : 64));
            }
        }
        seen = calls = 0;
        action = mode;
        try {
            if (push) {
                hopper.setCooldown(0);
                HopperBlockEntity.pushItemsTick(level, position, level.getBlockState(position), hopper);
            } else {
                HopperBlockEntity.suckInItems(level, hopper);
            }
        } finally {
            action = null;
        }
        int source = from.getItem(0).getCount();
        int destination = to.getItem(0).getCount();
        boolean correctType = from.getItem(0).is(mode == Action.REPLACE ? Items.GOLD_INGOT : Items.EMERALD);
        if (mode == Action.RENAME) {
            correctType &= from.getItem(0).has(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
        }
        boolean otherSlots = true;
        for (int i = 1; i < to.getContainerSize(); ++i) {
            otherSlots &= (mode == Action.PARTIAL || mode == Action.FULL)
                    ? to.getItem(i).getCount() == 64 : to.getItem(i).isEmpty();
        }
        int expectedFrom = switch (mode) {
            case NORMAL, PARTIAL -> 16;
            case CANCEL, FULL, RENAME -> 17;
            case REPLACE -> 3;
            case EDIT_IN_PLACE -> 9;
        };
        int expectedTo = switch (mode) {
            case NORMAL -> 1;
            case FULL, PARTIAL -> 64;
            default -> 0;
        };
        boolean ok = (mode == Action.FULL ? calls <= 1 : calls == 1)
                && (calls == 0 || seen == 17) && correctType && otherSlots
                && source == expectedFrom && destination == expectedTo
                && (expectedTo == 0 || to.getItem(0).is(Items.EMERALD));
        getLogger().info("HOPPER_CASE " + (push ? "push" : "pull") + " " + mode
                + " calls=" + calls + " seen=" + seen + " from=" + source
                + " to=" + destination + " type=" + correctType + " ok=" + ok);
    }
}
