package cn.hotcoco.cocoheart.verify;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 两个插件分别扮演领地与箱锁。两个角色登录后在同一地区检查物品最终归属。 */
public final class BoundaryTrial extends JavaPlugin implements Listener {
    private final AtomicInteger arrived = new AtomicInteger();
    private World world;
    private BoxRule lock;
    private boolean landDenied;
    private UUID lockedVehicle;
    private Container storage;
    private ServerPlayer owner;
    private ServerPlayer visitor;
    private int held;
    private int received;
    private boolean dragged;
    private boolean recoveryDrag;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_boundary"), "isolation");
        lock = (BoxRule) Bukkit.getPluginManager().getPlugin("CocoHeartBoxRule");
        require(lock != null && lock.isEnabled(), "missing second plugin");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        require(Set.of("CocoWest", "CocoEast").contains(player.getName()), "unknown client");
        player.getScheduler().runDelayed(this, tick -> player.teleportAsync(new Location(world, 48.5, -60, 7.5))
                .thenAccept(ok -> {
                    require(ok, "travel");
                    if (arrived.incrementAndGet() == 2) {
                        Bukkit.getRegionScheduler().runDelayed(this, world, 3, 0, run -> start(), 20);
                    }
                }), null, 6);
    }

    private void start() {
        var level = ((CraftWorld) world).getHandle();
        owner = ((CraftPlayer) Bukkit.getPlayerExact("CocoWest")).getHandle();
        visitor = ((CraftPlayer) Bukkit.getPlayerExact("CocoEast")).getHandle();
        var pos = new BlockPos(48, -60, 9);
        level.setBlock(pos, Blocks.BARREL.defaultBlockState(), 2);
        storage = (Container) level.getBlockEntity(pos);
        var barrel = (MenuProvider) storage;
        // 箱锁尚未登记，开服参数已经指定它是必需服务。
        require(owner.openMenu(barrel).isEmpty() && visitor.openMenu(barrel).isEmpty(), "missing on startup");
        BoxRule.register(this, (action, vehicle) -> !landDenied
                && !(action.equals("CHANGE") && vehicle != null && vehicle.equals(lockedVehicle)));
        lock.install();
        landDenied = true;
        require(owner.openMenu(barrel).isEmpty(), "land veto");
        landDenied = false;
        lock.denied = true;
        require(visitor.openMenu(barrel).isEmpty(), "lock veto");
        for (int i = 0; i < 5; i++) {
            Bukkit.getServicesManager().unregisterAll(lock);
            require(owner.openMenu(barrel).isEmpty(), "unregistered lock");
            lock.install();
            require(owner.openMenu(barrel).isPresent(), "lock did not recover");
            owner.closeContainer();
        }
        vehicle(EntityType.OAK_CHEST_BOAT);
        vehicle(EntityType.CHEST_MINECART);

        storage.setItem(0, new ItemStack(Items.EMERALD, 13));
        require(visitor.openMenu(barrel).isPresent(), "visitor window");
        lock.withdrawOn = "CHANGE";
        visitor.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, visitor);
        require(lock.changes == 1, "withdrawal not exercised");
        visitor.closeContainer();
        lock.install();
        hopper(level);
        lock.denied = false;

        // 真实点击包只用于拖动。等待客户端拿起八块砖并划过两个空格。
        storage.setItem(2, new ItemStack(Items.BRICK, 8));
        require(owner.openMenu(barrel).isPresent(), "drag window");
        getLogger().info("BOUNDARY_DRAG " + owner.containerMenu.containerId + " " + owner.containerMenu.getStateId());
    }

    private void vehicle(EntityType type) {
        var entity = (CraftEntity) world.spawnEntity(new Location(world, 49.5, -60, 8.5), type);
        lockedVehicle = entity.getUniqueId();
        var vehicle = entity.getHandle();
        var cargo = (Container) vehicle;
        cargo.setItem(0, new ItemStack(Items.QUARTZ, 9));
        require(visitor.openMenu((MenuProvider) vehicle).isPresent(), "vehicle open");
        visitor.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, visitor);
        require(visitor.containerMenu == visitor.inventoryMenu && cargo.countItem(Items.QUARTZ) == 9
                && visitor.getInventory().countItem(Items.QUARTZ) == 0, "vehicle change veto");
        lockedVehicle = null;
        entity.remove();
    }

    private void hopper(ServerLevel level) {
        var pos = new BlockPos(50, -59, 8);
        level.setBlock(pos.below(), Blocks.BARREL.defaultBlockState(), 2);
        level.setBlock(pos, Blocks.HOPPER.defaultBlockState(), 2);
        var source = (HopperBlockEntity) level.getBlockEntity(pos);
        var target = (Container) level.getBlockEntity(pos.below());
        source.setItem(0, new ItemStack(Items.DIAMOND, 17));
        lock.replaceOn = "INSERT";
        source.setCooldown(0);
        HopperBlockEntity.pushItemsTick(level, pos, source.getBlockState(), source);
        source.setCooldown(99999);
        require(lock.changes == 2 && lock.denied, "replacement not exercised");
        held = source.countItem(Items.DIAMOND);
        received = target.countItem(Items.DIAMOND);
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (recoveryDrag) {
            require(event.getRawSlots().equals(Set.of(5, 6)), "normal drag input");
            return;
        }
        require(!dragged && event.getWhoClicked().getUniqueId().equals(owner.getUUID())
                && event.getRawSlots().equals(Set.of(3, 4)) && event.getOldCursor().getAmount() == 8, "drag input");
        dragged = true;
        lock.replaceOn = "CHANGE";
        Bukkit.getRegionScheduler().runDelayed(this, world, 3, 0, run -> finish(), 3);
    }

    private void finish() {
        require(lock.changes == 3 && lock.denied, "drag not rechecked");
        owner.closeContainer();
        int barrel = storage.countItem(Items.EMERALD);
        int guest = visitor.getInventory().countItem(Items.EMERALD);
        int bricks = owner.getInventory().countItem(Items.BRICK);
        int left = storage.getItem(3).getCount();
        int right = storage.getItem(4).getCount();
        boolean pass = barrel == 13 && guest == 0 && held == 17 && received == 0
                && bricks == 8 && left == 0 && right == 0 && storage.countItem(Items.BRICK) == 0;
        if (pass) verifyRecovery();
        getLogger().info("WORLD_TRIAL_DONE boundary " + (pass ? "PASS" : "FAIL")
                + " plugins=2 missing=true vetoes=2 reinstalls=5 vehicles=2 changes=" + lock.changes
                + " barrel=" + barrel + " visitor=" + guest + " hopper=" + held + " target=" + received
                + " ownerBricks=" + bricks + " dragLeft=" + left + " dragRight=" + right + " recovered=" + pass);
    }

    // 只在三笔都挡住后解除拒绝，确认同一箱锁仍允许正常快捷移物和拖动。
    private void verifyRecovery() {
        lock.denied = false;
        require(visitor.openMenu((MenuProvider) storage).isPresent(), "reopen");
        visitor.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, visitor);
        require(visitor.getInventory().countItem(Items.EMERALD) == 13 && storage.getItem(0).isEmpty(), "allowed click");
        storage.setItem(2, new ItemStack(Items.CLAY_BALL, 8));
        recoveryDrag = true;
        var menu = visitor.containerMenu;
        menu.clicked(2, 0, ContainerInput.PICKUP, visitor);
        menu.clicked(-999, 0, ContainerInput.QUICK_CRAFT, visitor);
        menu.clicked(5, 1, ContainerInput.QUICK_CRAFT, visitor);
        menu.clicked(6, 1, ContainerInput.QUICK_CRAFT, visitor);
        menu.clicked(-999, 2, ContainerInput.QUICK_CRAFT, visitor);
        require(menu.getCarried().isEmpty() && storage.getItem(2).isEmpty()
                && storage.getItem(5).getCount() == 4 && storage.getItem(6).getCount() == 4
                && storage.countItem(Items.CLAY_BALL) == 8, "allowed drag");
        visitor.closeContainer();
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new IllegalStateException("boundary test " + label);
    }
}
