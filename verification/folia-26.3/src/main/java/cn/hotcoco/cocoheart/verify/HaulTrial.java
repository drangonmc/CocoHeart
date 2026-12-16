package cn.hotcoco.cocoheart.verify;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** 让已打开的运输船和箱子矿车靠游戏运动跨线，再让箱锁插件停用并重开世界。 */
public final class HaulTrial extends JavaPlugin implements Listener {
    private static final BlockPos BARREL = new BlockPos(14, -60, 7);
    private World world;
    private BoxRule lock;
    private ServerPlayer player;
    private UUID moving;
    private int lastOpen;
    private int blockedAt;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_haul"), "isolation");
        lock = (BoxRule) Bukkit.getPluginManager().getPlugin("CocoHeartBoxRule");
        require(lock != null && lock.isEnabled(), "missing lock");
        lock.install();
        BoxRule.registerPosition(this, (action, vehicle, x) -> {
            if (vehicle == null || !vehicle.equals(moving)) return true;
            if (action.equals("OPEN")) lastOpen = x;
            if (action.equals("CHANGE") && x >= 16) {
                blockedAt = x;
                return false;
            }
            return true;
        });
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var user = event.getPlayer();
        require(user.getName().equals("CocoTrial"), "actor");
        user.getScheduler().runDelayed(this, tick -> user.teleportAsync(new Location(world, 15.5, -60, 7.5))
                .thenAccept(ok -> {
                    require(ok, "travel");
                    user.getScheduler().runDelayed(this, task -> {
                        player = ((CraftPlayer) user).getHandle();
                        if ("haul-read".equals(System.getProperty("cocoheart.regionTrial"))) restart();
                        else launch(true);
                    }, null, 20);
                }), null, 6);
    }

    private void launch(boolean boat) {
        var start = new Location(world, 15.80, -59.5, boat ? 9.5 : 5.5);
        var entity = (CraftEntity) world.spawnEntity(start, boat ? EntityType.OAK_CHEST_BOAT : EntityType.CHEST_MINECART);
        entity.setGravity(false);
        entity.setInvulnerable(true);
        var cargo = (Container) entity.getHandle();
        moving = entity.getUniqueId();
        lastOpen = blockedAt = -1;
        cargo.setItem(0, new ItemStack(boat ? Items.QUARTZ : Items.AMETHYST_SHARD, 9));
        cargo.setItem(5, new ItemStack(Items.CLAY_BALL, boat ? 2 : 3));
        require(player.openMenu((MenuProvider) cargo).isPresent() && lastOpen == 15, "open before boundary");
        entity.setVelocity(new Vector(0.6, 0, 0));
        afterMove(entity, boat, 12);
    }

    private void afterMove(CraftEntity entity, boolean boat, int left) {
        player.getBukkitEntity().getScheduler().runDelayed(this, task -> {
            require(left > 0 && Bukkit.isOwnedByCurrentRegion(entity), "movement stalled");
            int x = entity.getLocation().getBlockX();
            if (x < 16) {
                afterMove(entity, boat, left - 1);
                return;
            }
            entity.setVelocity(new Vector());
            var cargo = (Container) entity.getHandle();
            var item = boat ? Items.QUARTZ : Items.AMETHYST_SHARD;
            require(player.containerMenu.slots.getFirst().container == cargo, "window lost");
            player.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, player);
            require(blockedAt == x && lastOpen == x && player.containerMenu == player.inventoryMenu,
                    "did not use current position");
            require(cargo.getItem(0).getCount() == 9 && player.getInventory().countItem(item) == 0, "denied cargo");
            moving = null;
            require(player.openMenu((MenuProvider) cargo).isPresent(), "reopen");
            player.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, player);
            require(player.getInventory().countItem(item) == 9 && cargo.getItem(0).isEmpty(), "authorized cargo");
            player.closeContainer();
            identity(entity, boat, "depart");
            getLogger().info("WORLD_TRIAL haul " + (boat ? "boat" : "cart") + " from=15 to=" + x
                    + " blockedAt=" + blockedAt + " deniedHeld=9 authorizedTaken=9");
            if (boat) launch(false);
            else stopLock();
        }, null, 1);
    }

    private void stopLock() {
        var level = player.level();
        level.setBlock(BARREL, Blocks.BARREL.defaultBlockState(), 2);
        var barrel = (Container) level.getBlockEntity(BARREL);
        barrel.setItem(0, new ItemStack(Items.EMERALD, 13));
        require(player.openMenu((MenuProvider) barrel).isPresent(), "barrel before stop");
        var actor = player.getBukkitEntity();
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            Bukkit.getPluginManager().disablePlugin(lock);
            require(!lock.isEnabled() && Bukkit.getServicesManager().getRegistrations(lock).isEmpty(), "still registered");
            actor.getScheduler().runDelayed(this, task -> {
                require(player.containerMenu == player.inventoryMenu, "window stayed open");
                require(player.openMenu((MenuProvider) barrel).isEmpty(), "opened while unavailable");
                require(barrel.getItem(0).getCount() == 13 && player.getInventory().countItem(Items.EMERALD) == 0,
                        "barrel contents during outage");
                getLogger().info("WORLD_TRIAL_DONE haul PASS disabled=true registered=0 closed=true barrel=13");
            }, null, 4);
        });
    }

    private void restart() {
        checkCargo(EntityType.OAK_CHEST_BOAT, 2);
        checkCargo(EntityType.CHEST_MINECART, 3);
        var bag = player.getInventory();
        require(bag.countItem(Items.QUARTZ) == 9 && bag.countItem(Items.AMETHYST_SHARD) == 9
                && bag.countItem(Items.EMERALD) == 0, "wrong player cargo");
        var barrel = (Container) player.level().getBlockEntity(BARREL);
        require(barrel.getItem(0).getCount() == 13 && player.openMenu((MenuProvider) barrel).isPresent(), "barrel recovery");
        player.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, player);
        require(barrel.isEmpty() && bag.countItem(Items.EMERALD) == 13, "recovered lock prevented access");
        player.closeContainer();
        getLogger().info("WORLD_TRIAL_DONE haul PASS restarted=true boatSlot5=2 cartSlot5=3 quartz=9 amethyst=9 emerald=13");
    }

    private void checkCargo(EntityType type, int left) {
        var found = world.getNearbyEntities(new Location(world, 16, -59, 7), 12, 8, 10).stream()
                .filter(entity -> entity.getType() == type).toList();
        require(found.size() == 1 && found.getFirst().getLocation().getBlockX() >> 4 == 1, "lost or duplicate vehicle");
        identity((CraftEntity) found.getFirst(), type == EntityType.OAK_CHEST_BOAT, "read");
        var cargo = (Container) ((CraftEntity) found.getFirst()).getHandle();
        require(cargo.getItem(0).isEmpty() && cargo.getItem(5).is(Items.CLAY_BALL)
                && cargo.getItem(5).getCount() == left && cargo.countItem(Items.CLAY_BALL) == left, "remaining cargo");
    }

    private void identity(CraftEntity entity, boolean boat, String phase) {
        var bag = player.getInventory();
        for (int i = 0; i < bag.getContainerSize(); i++) {
            var stack = bag.getItem(i);
            if (stack.is(boat ? Items.QUARTZ : Items.AMETHYST_SHARD) && stack.getCount() == 9) {
                getLogger().info("HAUL_ID " + phase + " " + (boat ? "boat" : "cart")
                        + " " + entity.getUniqueId() + " " + i);
                return;
            }
        }
        throw new IllegalStateException("missing cargo stack");
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("cargo test " + reason);
    }
}
