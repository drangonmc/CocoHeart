package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Container;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/** 两端隔开二十个区块。出发地必须真的卸载，不能用清空测试账本代替。 */
public final class DepartureTrial extends JavaPlugin implements Listener {
    private final String phase = System.getProperty("trial.phase");
    private final boolean take = "target".equals(System.getProperty("trial.save"));
    private World world;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && "cocoheart_trial_departure".equals(world.getName()), "world");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            for (int x = 96; x <= 116; ++x) world.setChunkForceLoaded(x, 0, true);
        });
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        require("CocoTrial".equals(p.getName()), "actor");
        p.setInvulnerable(true);
        p.getScheduler().runDelayed(this, task -> p.teleportAsync(new Location(world, 1576.5, -60, 8.5))
                .thenAccept(ok -> {
                    require(ok, "travel");
                    p.getScheduler().runDelayed(this, ignored -> ready(p), null, 66);
                }), null, 7);
    }

    private Item[] items(int x) {
        require(Bukkit.isOwnedByCurrentRegion(world, x, 0), "foreign chunk " + x);
        return Arrays.stream(world.getChunkAt(x, 0).getEntities()).filter(Item.class::isInstance).map(Item.class::cast)
                .filter(item -> item.getItemStack().getType() == Material.DIAMOND).toArray(Item[]::new);
    }

    private int ground(int x) {
        return Arrays.stream(items(x)).mapToInt(item -> item.getItemStack().getAmount()).sum();
    }

    private int stored() {
        var box = (Container) world.getBlockAt(1864, -60, 8).getState();
        return box.getInventory().all(Material.DIAMOND).values().stream().mapToInt(ItemStack::getAmount).sum();
    }

    private void ready(Player p) {
        require(Bukkit.isOwnedByCurrentRegion(world, 96, 0) && Bukkit.isOwnedByCurrentRegion(world, 116, 0), "two ends");
        if ("seed".equals(phase)) {
            world.getBlockAt(1864, -60, 8).setType(Material.HOPPER);
            world.dropItem(new Location(world, 1544.5, -56, 8.5), new ItemStack(Material.DIAMOND, 7), item -> {
                item.setGravity(false);
                item.setVelocity(new Vector());
                item.setPickupDelay(10000);
            });
        }
        if (!"cut".equals(phase)) {
            getLogger().info("BOUNDARY_ITEMS " + ground(96) + "/" + ground(116) + "/" + stored());
            getLogger().info("BOUNDARY_DONE");
            return;
        }
        require(ground(96) == 7 && ground(116) == 0 && stored() == 0, "saved origin");
        var handle = (ItemEntity) ((CraftEntity) items(96)[0]).getHandle();
        handle.setPos(1864.5, -56, 8.5);
        require(ground(96) == 0 && ground(116) == 7 && handle.chunkPosition().x() == 116, "arrival");
        p.teleportAsync(new Location(world, 2190.5, -60, 8.5)).thenAccept(ok -> {
            require(ok, "leave");
            Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                for (int x = 96; x < 116; ++x) world.setChunkForceLoaded(x, 0, false);
                waitForUnload(handle);
            });
        });
    }

    private void waitForUnload(ItemEntity handle) {
        AtomicInteger attempts = new AtomicInteger();
        Bukkit.getRegionScheduler().runAtFixedRate(this, world, 116, 0, task -> {
            require(attempts.incrementAndGet() <= 130, "origin stayed loaded");
            var level = ((CraftWorld) world).getHandle();
            if (world.isChunkLoaded(96, 0) ||
                    level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(96, 0) != null) return;
            task.cancel();
            Bukkit.getAsyncScheduler().runNow(this, job -> {
                MoonriseRegionFileIO.flush(level);
                Bukkit.getRegionScheduler().run(this, world, 116, 0, check -> {
                    require(level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(96, 0) == null && ground(116) == 7, "unload proof");
                    getLogger().info("BOUNDARY_UNLOADED source=96 target=116");
                    if (take) {
                        var hopper = (HopperBlockEntity) level.getBlockEntity(new net.minecraft.core.BlockPos(1864, -60, 8));
                        require(HopperBlockEntity.addItem(hopper, handle), "pickup");
                        hopper.setChanged();
                    }
                    require(stored() == (take ? 7 : 0) && ground(116) == (take ? 0 : 7), "location");
                    getLogger().info("BOUNDARY_ITEMS 0/" + ground(116) + "/" + stored());
                    getLogger().info(take ? "BOUNDARY_DONE" : "BOUNDARY_CUT");
                });
            });
        }, 3, 5);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("departure " + message);
    }
}
