package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.protection.ContainerAccess;
import cn.hotcoco.cocoheart.protection.ContainerAccess.Action;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.animal.equine.AbstractChestedHorse;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.HorseInventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 打开带箱驴的真实界面，再在数字键取物的两次检查中分别改变坐骑。 */
public final class MountcheckTrial extends JavaPlugin implements Listener {
    private enum Test {
        NORMAL(null, null), OPEN_ONLY(null, null),
        OPEN_DENY(Action.OPEN, Change.DENY), CHANGE_DENY(Action.CHANGE, Change.DENY),
        OPEN_REMOVE(Action.OPEN, Change.REMOVE), CHANGE_REMOVE(Action.CHANGE, Change.REMOVE),
        OPEN_MOVE(Action.OPEN, Change.MOVE), CHANGE_MOVE(Action.CHANGE, Change.MOVE),
        OPEN_REPLACE(Action.OPEN, Change.REPLACE), CHANGE_REPLACE(Action.CHANGE, Change.REPLACE);

        final Action when;
        final Change change;

        Test(Action when, Change change) {
            this.when = when;
            this.change = change;
        }
    }

    private enum Change { DENY, REMOVE, MOVE, REPLACE }

    private AbstractChestedHorse mount;
    private Test test;
    private int opens;
    private int changes;

    @Override public void onEnable() {
        require(Bukkit.hasWhitelist() && !Bukkit.getOnlineMode() && "127.0.0.1".equals(Bukkit.getIp())
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_mountcheck"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        ContainerAccess.register(this, this::decision);
        getLogger().info("TRADE_READY mountcheck");
    }

    private boolean decision(ContainerAccess.Request request) {
        if (test == null || !mount.getUUID().equals(request.vehicle())) return true;
        if (request.action() == Action.OPEN) opens++;
        if (request.action() == Action.CHANGE) changes++;
        if (request.action() != test.when) return true;
        switch (test.change) {
            case DENY -> { return false; }
            case REMOVE -> mount.discard();
            case MOVE -> mount.setPos(mount.getX() + 3, mount.getY(), mount.getZ());
            case REPLACE -> mount.createInventory();
        }
        return true;
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var actor = event.getPlayer();
        require(!actor.isOp() && actor.getName().equals("CocoTrial"), "actor");
        actor.getScheduler().runDelayed(this, task -> {
            var player = ((CraftPlayer) actor).getHandle();
            for (var sample : Test.values()) exercise(player, sample);
            getLogger().info("TRADE_DONE live mountcheck cases=" + Test.values().length);
        }, null, 15);
    }

    private void exercise(ServerPlayer player, Test sample) {
        var actor = player.getBukkitEntity();
        var entity = actor.getWorld().spawnEntity(actor.getLocation().add(0, 0, 2), EntityType.DONKEY);
        mount = (AbstractChestedHorse) ((CraftEntity) entity).getHandle();
        mount.setChest(true);
        mount.createInventory();
        var cargo = mount.inventory;
        cargo.setItem(0, new ItemStack(Items.EMERALD, 13));
        var bag = player.getInventory();
        require(bag.isEmpty(), "initial bag");
        player.openHorseInventory(mount, cargo);
        var menu = player.containerMenu;
        require(menu instanceof HorseInventoryMenu && menu.stillValid(player), "initial menu");
        // 正常开窗之后才设置回调。仓库第 1 格前面有鞍和护甲两个专用格。
        test = sample;
        changes = opens = 0;
        if (sample == Test.OPEN_ONLY) {
            require(ContainerAccess.menu(menu, player, false), "open only");
        } else {
            menu.clicked(2, 8, ContainerInput.SWAP, player);
        }
        test = null;
        int expectedChanges = sample.when == Action.OPEN || sample == Test.OPEN_ONLY ? 0 : 1;
        boolean took = sample == Test.NORMAL;
        boolean current = player.containerMenu == menu;
        getLogger().info("MOUNT_RESULT " + sample + " open=" + opens + " change=" + changes
                + " current=" + current + " cargo=" + cargo.countItem(Items.EMERALD)
                + " bag=" + bag.countItem(Items.EMERALD));
        require(opens == 1 && changes == expectedChanges, "callback count " + sample);
        require(current == (took || sample == Test.OPEN_ONLY), "still open " + sample);
        require(menu.getCarried().isEmpty(), "cursor");
        if (took) {
            require(cargo.isEmpty() && bag.getItem(8).is(Items.EMERALD)
                    && bag.getItem(8).getCount() == 13 && bag.countItem(Items.EMERALD) == 13, "recipient");
        } else {
            require(bag.isEmpty() && cargo.getItem(0).is(Items.EMERALD)
                    && cargo.getItem(0).getCount() == 13 && cargo.countItem(Items.EMERALD) == 13, "old storage");
            if (sample.change == Change.REPLACE) {
                require(cargo != mount.inventory && mount.inventory.getItem(0).is(Items.EMERALD)
                        && mount.inventory.getItem(0).getCount() == 13, "new storage");
            }
        }
        if (current) player.closeContainer();
        if (!mount.isRemoved()) mount.discard();
        if (took) bag.setItem(8, ItemStack.EMPTY);
    }

    private static void require(boolean ok, String name) {
        if (!ok) throw new IllegalStateException("mount " + name);
    }
}
