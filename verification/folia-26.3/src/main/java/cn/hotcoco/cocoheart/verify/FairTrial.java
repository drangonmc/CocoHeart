package cn.hotcoco.cocoheart.verify;

import com.mojang.authlib.GameProfile;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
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

/** 只有试验插件会故意延迟一次回答。两地只交换标识和计数，所有世界操作均在归属地区执行。 */
public final class FairTrial extends JavaPlugin implements Listener {
    private static final int WEST = -1536;
    private static final int EAST = 1536;
    private static final UUID NPC = UUID.fromString("3a20f451-40b6-4f76-8624-a69010f90001");
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger pulses = new AtomicInteger();
    private final AtomicBoolean overlapping = new AtomicBoolean();
    private final AtomicBoolean finished = new AtomicBoolean();
    private final AtomicBoolean slow = new AtomicBoolean();
    private volatile long eastRegion;
    private volatile long westRegion;
    private volatile boolean staleClosed;
    private volatile boolean grant;
    private volatile UUID shipment;
    private World world;
    private String denied = "";
    private int rejected;
    private boolean npcAllowed;
    private boolean denyVisitor;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_fair"), "isolation");
        var lock = (BoxRule) Bukkit.getPluginManager().getPlugin("CocoHeartBoxRule");
        require(lock != null && lock.isEnabled(), "lock");
        lock.install();
        BoxRule.registerActor(this, this::allows);
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private boolean allows(String action, UUID vehicle, int x, UUID player) {
        if (x >= 0) return vehicle == null || !vehicle.equals(shipment) || !action.equals("CHANGE") || grant;
        if (NPC.equals(player)) return npcAllowed;
        if (player == null) return !action.equals(denied);
        if (action.equals("OPEN") && denyVisitor) {
            rejected++;
            return false;
        }
        if (action.equals("CHANGE") && slow.compareAndSet(true, false)) {
            overlapping.set(true);
            try {
                Thread.sleep(350);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            } finally {
                overlapping.set(false);
            }
            throw new IllegalStateException("isolated slow rule");
        }
        return true;
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        boolean east = p.getName().equals("CocoEast");
        require(east || p.getName().equals("CocoWest"), "actor");
        p.getScheduler().runDelayed(this, tick -> p.teleportAsync(new Location(world, (east ? EAST : WEST) + 2.5, -60, 7.5))
                .thenAccept(ok -> {
                    require(ok, "arrival");
                    p.getScheduler().runDelayed(this, task -> setup(((CraftPlayer) p).getHandle(), east), null, 15);
                }), null, 6);
    }

    private void setup(ServerPlayer user, boolean east) {
        var pos = new BlockPos((east ? EAST : WEST) + 2, -60, 9);
        var level = user.level();
        level.setBlock(pos, Blocks.BARREL.defaultBlockState(), 2);
        var barrel = (Container) level.getBlockEntity(pos);
        if (east) {
            eastRegion = TickRegionScheduler.getCurrentRegion().id;
            user.getBukkitEntity().getScheduler().runAtFixedRate(this, task -> {
                if (finished.get()) {
                    task.cancel();
                    return;
                }
                if (!overlapping.get()) return;
                require(user.openMenu((MenuProvider) barrel).isPresent(), "unrelated barrel");
                user.closeContainer();
                if (overlapping.get()) pulses.incrementAndGet();
            }, null, 1, 1);
        } else {
            westRegion = TickRegionScheduler.getCurrentRegion().id;
            barrel.setItem(0, new ItemStack(Items.EMERALD, 13));
        }
        if (ready.incrementAndGet() == 2) {
            Bukkit.getRegionScheduler().runDelayed(this, world, WEST >> 4, 0, task -> west(), 5);
        }
    }

    private static ServerPlayer local(String name) {
        var user = (CraftPlayer) Bukkit.getPlayerExact(name);
        require(user != null && Bukkit.isOwnedByCurrentRegion(user), "not local");
        return user.getHandle();
    }

    private void west() {
        var user = local("CocoWest");
        require(westRegion != eastRegion && !Bukkit.isOwnedByCurrentRegion(world, EAST >> 4, 0), "regions merged");
        var barrel = (Container) user.level().getBlockEntity(new BlockPos(WEST + 2, -60, 9));
        var menu = (MenuProvider) barrel;
        require(user.openMenu(menu).isPresent(), "west open");
        slow.set(true);
        user.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, user);
        require(!slow.get() && user.containerMenu == user.inventoryMenu && pulses.get() >= 2, "slow rule isolation");
        denyVisitor = true;
        for (int i = 0; i < 128; i++) require(user.openMenu(menu).isEmpty(), "repeat denial");
        require(rejected >= 128 && barrel.getItem(0).getCount() == 13
                && user.getInventory().countItem(Items.EMERALD) == 0, "unintended move");
        require(helper(barrel, user).equals("DENY") && helper(barrel, null).equals("DENY"), "helper");
        denyVisitor = false;
        require(helper(barrel, user).equals("ALLOW"), "restored helper");
        fake(user, barrel);
        hopper(user);
        getLogger().info("WORLD_TRIAL fair regionsDifferent=true eastOpens=" + pulses.get()
                + " rejected=" + rejected + " retained=13 helper=true fake=true hopper=true");
        launch(user, true);
    }

    private String helper(Container storage, ServerPlayer user) {
        try {
            var api = Class.forName("cn.hotcoco.cocoheart.protection.ContainerAccess");
            var action = Class.forName(api.getName() + "$Action");
            return api.getMethod("check", Container.class, action, ServerPlayer.class)
                    .invoke(null, storage, action.getField("OPEN").get(null), user).toString();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void fake(ServerPlayer owner, Container barrel) {
        var level = owner.level();
        var npc = new ServerPlayer(level.getServer(), level, new GameProfile(NPC, "CocoTestNPC"),
                ClientInformation.createDefault());
        npc.setPos(owner.getX(), owner.getY(), owner.getZ());
        require(!npc.isRealPlayer && npc.connection == null && helper(barrel, npc).equals("DENY"), "fake identity");
        var window = ChestMenu.threeRows(100, npc.getInventory(), barrel);
        window.clicked(0, 0, ContainerInput.QUICK_MOVE, npc);
        require(barrel.getItem(0).getCount() == 13 && npc.getInventory().countItem(Items.EMERALD) == 0, "fake denial");
        npcAllowed = true;
        require(helper(barrel, npc).equals("ALLOW"), "fake allow");
        window.clicked(0, 0, ContainerInput.QUICK_MOVE, npc);
        require(barrel.isEmpty() && npc.getInventory().countItem(Items.EMERALD) == 13, "authorized fake");
        window.removed(npc);
        npcAllowed = false;
    }

    private void hopper(ServerPlayer user) {
        var level = user.level();
        var pos = new BlockPos(WEST + 4, -59, 8);
        level.setBlock(pos.below(), Blocks.BARREL.defaultBlockState(), 2);
        level.setBlock(pos, Blocks.HOPPER.defaultBlockState(), 2);
        var source = (HopperBlockEntity) level.getBlockEntity(pos);
        var target = (Container) level.getBlockEntity(pos.below());
        source.setItem(0, new ItemStack(Items.DIAMOND, 17));
        for (String rule : new String[]{"TAKE", "INSERT", ""}) {
            denied = rule;
            source.setCooldown(0);
            HopperBlockEntity.pushItemsTick(level, pos, source.getBlockState(), source);
            int moved = rule.isEmpty() ? 1 : 0;
            require(source.countItem(Items.DIAMOND) == 17 - moved && target.countItem(Items.DIAMOND) == moved, "hopper " + rule);
        }
        source.setCooldown(99999);
    }

    private void launch(ServerPlayer west, boolean boat) {
        grant = staleClosed = false;
        var vehicle = (CraftEntity) world.spawnEntity(new Location(world, WEST + 3.5, -59.5, 8.5),
                boat ? EntityType.OAK_CHEST_BOAT : EntityType.CHEST_MINECART);
        vehicle.setGravity(false);
        shipment = vehicle.getUniqueId();
        var cargo = (Container) vehicle.getHandle();
        cargo.setItem(0, new ItemStack(boat ? Items.QUARTZ : Items.AMETHYST_SHARD, 9));
        require(west.openMenu((MenuProvider) cargo).isPresent(), "origin window");
        vehicle.teleportAsync(new Location(world, EAST + 3.5, -59.5, 8.5)).thenAccept(ok -> {
            require(ok, "handover");
            Bukkit.getRegionScheduler().runDelayed(this, world, WEST >> 4, 0, task -> {
                var old = local("CocoWest");
                require(old.containerMenu == old.inventoryMenu && !helper(cargo, old).equals("ALLOW"), "stale origin");
                staleClosed = true;
                Bukkit.getRegionScheduler().runDelayed(this, world, EAST >> 4, 0, next -> arrive(boat), 3);
            }, 4);
        });
    }

    private void arrive(boolean boat) {
        var east = local("CocoEast");
        require(staleClosed && TickRegionScheduler.getCurrentRegion().id != westRegion
                && !Bukkit.isOwnedByCurrentRegion(world, WEST >> 4, 0), "not a separate destination");
        var found = world.getNearbyEntities(new Location(world, EAST + 3.5, -59.5, 8.5), 4, 4, 4)
                .stream().filter(v -> v.getUniqueId().equals(shipment)).toList();
        require(found.size() == 1, "arrival count");
        var cargo = (Container) ((CraftEntity) found.getFirst()).getHandle();
        var item = boat ? Items.QUARTZ : Items.AMETHYST_SHARD;
        require(east.openMenu((MenuProvider) cargo).isPresent(), "destination open");
        east.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, east);
        require(cargo.getItem(0).getCount() == 9 && east.getInventory().countItem(item) == 0, "destination denial");
        grant = true;
        require(east.openMenu((MenuProvider) cargo).isPresent(), "reopen");
        east.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, east);
        require(cargo.isEmpty() && east.getInventory().countItem(item) == 9, "destination transfer");
        east.closeContainer();
        getLogger().info("WORLD_TRIAL fair " + (boat ? "boat" : "cart") + " staleClosed=true denied=9 taken=9");
        Bukkit.getRegionScheduler().runDelayed(this, world, WEST >> 4, 0, task -> {
            var west = local("CocoWest");
            require(west.getInventory().countItem(item) == 0, "wrong recipient");
            if (boat) launch(west, false);
            else {
                finished.set(true);
                getLogger().info("WORLD_TRIAL_DONE fair PASS distance=3072 vehicles=2 helper=true npc=true hopper=true");
            }
        }, 3);
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("fair " + reason);
    }
}
