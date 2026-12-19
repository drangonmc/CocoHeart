package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 在游戏原生开窗回调中传送，或带着已拿起的物品离开。原地和目标分别只读各自的内容。 */
public final class WindowTrial extends JavaPlugin implements Listener {
    private static final BlockPos BOX = new BlockPos(1537, -60, 8);
    private static final int FAR = 8192;
    private final String phase = System.getProperty("trial.phase");
    private final String mode = System.getProperty("trial.cut");
    private final AtomicInteger finished = new AtomicInteger();
    private volatile Player player;
    private volatile World home;
    private volatile World target;
    private volatile long owner;
    private volatile boolean armed, cancelled, attached, secondOpen, reentrant;
    private volatile int opened, closed, viewers, storageCount, bagCount, cursor;

    private static void require(boolean value, String what) {
        if (!value) throw new IllegalStateException("window " + what);
    }

    @Override public void onEnable() {
        home = Bukkit.getWorlds().getFirst();
        require(home.getName().equals("cocoheart_trial_window") && Bukkit.getIp().equals("127.0.0.1"), "expected test world");
        target = mode.endsWith("world") ? Bukkit.getWorlds().stream()
                .filter(w -> w.getEnvironment() == World.Environment.NETHER).findFirst().orElseThrow() : home;
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY window");
    }

    @EventHandler public void joined(PlayerJoinEvent event) {
        var actor = event.getPlayer();
        require(player == null && actor.getName().equals("CocoWest"), "actor");
        player = actor;
        actor.setInvulnerable(true);
        actor.setAllowFlight(true);
        actor.setFlying(true);
        actor.getScheduler().runDelayed(this, task -> {
            if (phase.equals("read") || phase.equals("again")) {
                require(actor.getWorld() == target && actor.getLocation().getBlockX() == FAR, "saved location");
                checkArrival();
            } else {
                actor.teleportAsync(new Location(home, 1536.5, -60, 8.5)).thenAccept(ok -> {
                    require(ok, "initial teleport");
                    actor.getScheduler().runDelayed(this, ready -> begin(), null, 15);
                });
            }
        }, null, 6);
    }

    private ServerPlayer user() {
        require(Bukkit.isOwnedByCurrentRegion(player), "player owner");
        return ((CraftPlayer)player).getHandle();
    }

    private void begin() {
        ServerPlayer user = user();
        owner = TickRegionScheduler.getCurrentRegion().id;
        if (phase.equals("seed")) {
            user.level().setBlock(BOX, Blocks.BARREL.defaultBlockState(), 3);
            ((Container)user.level().getBlockEntity(BOX)).setItem(4, new net.minecraft.world.item.ItemStack(Items.EMERALD, 13));
            player.getInventory().setItem(6, new org.bukkit.inventory.ItemStack(Material.DIAMOND, 7));
            getLogger().info("TRADE_DONE seed placed");
            return;
        }
        require(phase.equals("live"), "phase");
        var provider = (MenuProvider) user.level().getBlockEntity(BOX);
        require(((Container)provider).getItem(4).getCount() == 13, "initial goods");
        cancelled = true;
        require(user.openMenu(provider).isEmpty(), "cancelled open");
        require(!cancelled && user.containerMenu == user.inventoryMenu && ((Container)provider).getViewers().isEmpty(), "cancel cleanup");
        armed = !mode.startsWith("held");
        boolean openedMenu;
        if (mode.startsWith("bukkit") || mode.startsWith("nested")) {
            var barrel = (org.bukkit.block.Barrel)home.getBlockAt(BOX.getX(), BOX.getY(), BOX.getZ()).getState();
            openedMenu = player.openInventory(barrel.getInventory()) != null;
        } else openedMenu = user.openMenu(provider).isPresent();
        getLogger().info("WINDOW_RESULT opened=" + openedMenu + " at=" + mode);
        if (!mode.startsWith("held")) {
            require(!armed && !reentrant, "missing open event");
            return;
        }
        require(openedMenu, "regular opening");
        user.containerMenu.clicked(4, 0, ContainerInput.PICKUP, user);
        require(user.containerMenu.getCarried().is(Items.EMERALD) && user.containerMenu.getCarried().getCount() == 13,
                "pickup cursor");
        depart();
    }

    @EventHandler public void opening(InventoryOpenEvent event) {
        if (event.getPlayer() != player) return;
        if (reentrant && event.getInventory().getType() == InventoryType.CHEST) {
            reentrant = false;
            depart();
            return;
        }
        if (event.getInventory().getType() != InventoryType.BARREL) return;
        if (cancelled) {
            event.setCancelled(true);
            cancelled = false;
            return;
        }
        opened++;
        if (armed) {
            armed = false;
            if (mode.startsWith("nested")) {
                var nested = Bukkit.createInventory(null, 9);
                reentrant = true;
                require(player.openInventory(nested) == null, "nested menu must not follow");
                require(nested.getViewers().isEmpty(), "nested viewer left behind");
            } else {
                depart();
            }
        }
    }

    @EventHandler public void closing(InventoryCloseEvent event) {
        if (event.getPlayer() == player && event.getInventory().getType() == InventoryType.BARREL) {
            closed++;
            getLogger().info("WINDOW_CLOSED oldOwner=" + (owner == TickRegionScheduler.getCurrentRegion().id)
                    + " reason=" + event.getReason());
        }
    }

    private void depart() {
        var destination = new Location(target, FAR + .5, target == home ? -60 : 120, 8.5);
        player.teleportAsync(destination).whenComplete((ok, error) -> {
            if (error != null || !Boolean.TRUE.equals(ok)) {
                getLogger().severe("transfer failed");
                return;
            }
            player.getScheduler().runDelayed(this, ready -> checkArrival(), null, 6);
        });
    }

    private void checkArrival() {
        var actor = user();
        require(player.getWorld() == target && player.getLocation().getBlockX() == FAR, "destination");
        require(!Bukkit.isOwnedByCurrentRegion(home, BOX.getX() >> 4, 0), "not separated");
        attached = actor.containerMenu != actor.inventoryMenu;
        cursor = actor.containerMenu.getCarried().getCount();
        var bag = player.getInventory();
        require(new org.bukkit.inventory.ItemStack(Material.DIAMOND, 7).equals(bag.getItem(6)), "identity slot");
        bagCount = bag.all(Material.EMERALD).values().stream().mapToInt(org.bukkit.inventory.ItemStack::getAmount).sum();
        getLogger().info("WINDOW_ARRIVED attached=" + attached + " carried=" + cursor + " bag=" + bagCount);
        if (!attached) {
            var fresh = Bukkit.createInventory(null, 9);
            secondOpen = player.openInventory(fresh) != null;
            if (secondOpen) player.closeInventory();
            player.saveData();
        }
        // 在出发地读回真实容器，不能由目的地线程触碰旧格子。
        Bukkit.getRegionScheduler().run(this, home, BOX.getX() >> 4, 0, original -> {
            var level = ((org.bukkit.craftbukkit.CraftWorld) home).getHandle();
            require(Bukkit.isOwnedByCurrentRegion(home, BOX.getX() >> 4, 0), "source owner");
            level.getChunk(BOX.getX() >> 4, 0);
            var source = (Container)level.getBlockEntity(BOX);
            viewers = source.getViewers().size();
            var slot = source.getItem(4);
            require(slot.isEmpty() || slot.is(Items.EMERALD), "source type");
            storageCount = slot.getCount();
            for (int i = 0; i < source.getContainerSize(); i++) {
                if (i != 4) require(source.getItem(i).isEmpty(), "unexpected item");
            }
            complete();
        });
        complete();
    }

    private void complete() {
        if (finished.incrementAndGet() != 2) return;
        getLogger().info("TRADE_DONE " + phase + " old=" + attached + " viewers=" + viewers
                + " source=" + storageCount + " bag=" + bagCount + " cursor=" + cursor + " fresh=" + secondOpen
                + " opens=" + opened + " closes=" + closed);
    }
}
