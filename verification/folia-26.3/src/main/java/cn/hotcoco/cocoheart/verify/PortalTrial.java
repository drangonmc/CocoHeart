package cn.hotcoco.cocoheart.verify;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DispenserBlock;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Item;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 两端各有真实的下界门和投掷器。首轮互通后，不再向任一地区安排定时任务或添加加载请求。 */
public final class PortalTrial extends JavaPlugin implements Listener {
    private final AtomicInteger notices = new AtomicInteger();
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger elapsed = new AtomicInteger();
    private final AtomicInteger checked = new AtomicInteger();
    private volatile boolean released;
    private volatile boolean reading;
    private List<Station> stations;

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_portal"));
        var nether = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.NETHER)
                .findFirst().orElseThrow();
        stations = List.of(new Station(world, new BlockPos(3268, 84, 12228), Material.EMERALD),
                new Station(nether, new BlockPos(408, 84, 1528), Material.DIAMOND));
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            for (var station : stations) {
                station.hold(true);
                station.later(station::build);
            }
        }, 4);
    }

    @EventHandler
    public void onPortal(org.bukkit.event.entity.EntityPortalEvent event) {
        if (!(event.getEntity() instanceof Item item)) return;
        var type = item.getItemStack().getType();
        if (type != Material.DIAMOND && type != Material.EMERALD) return;
        require(Bukkit.isOwnedByCurrentRegion(item) && item.isValid() && event.getFrom().getWorld() == item.getWorld());
        getLogger().info("WORLD_TRIAL portal_event=" + type + " count=" + notices.incrementAndGet()
                + " released=" + released + " elapsed=" + elapsed.get() + " at=" + System.nanoTime());
    }

    @EventHandler
    public void onTransfer(InventoryMoveItemEvent event) {
        var loc = event.getSource().getLocation();
        if (loc == null) return;
        for (var station : stations) {
            if (station.world == loc.getWorld() && station.hopper.equals(new BlockPos(
                    loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()))) {
                station.pulse();
            }
        }
    }

    @EventHandler
    public void onItem(EntityAddToWorldEvent event) {
        if (reading || !(event.getEntity() instanceof Item drop)) return;
        for (var station : stations) {
            if (station.world != event.getWorld()) continue;
            Material type = drop.getItemStack().getType();
            for (var source : stations) {
                if (source.sender != type) continue;
                var loc = drop.getLocation();
                require(Math.abs(loc.getX() - station.gate.getX()) < 4 && Math.abs(loc.getZ() - station.gate.getZ()) < 4);
                if (station == source) {
                    require(drop.getItemStack().getAmount() == 1 && source.sent.add(drop.getUniqueId()));
                } else {
                    require(source.sent.contains(drop.getUniqueId()) && source.received.add(drop.getUniqueId()));
                    getLogger().info("WORLD_TRIAL arrived=" + type + " count=" + source.received.size()
                            + " released=" + released + " elapsed=" + elapsed.get());
                }
            }
        }
    }

    private void monitor() {
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
            if (!released) {
                if (stations.stream().anyMatch(site -> site.received.isEmpty())) return;
                for (var site : stations) site.hold(false);
                released = true;
                getLogger().info("WORLD_TRIAL both force loads removed");
            }
            int ticks = elapsed.addAndGet(5);
            require(ticks < 1200);
            if (stations.stream().anyMatch(Station::loaded)) return;
            task.cancel();
            boolean ok = notices.get() == 8 && stations.stream().allMatch(s -> s.sent.size() == 4 && s.sent.equals(s.received)
                    && s.afterExpiry && s.delivered == 64);
            getLogger().info("WORLD_TRIAL unloaded=2 elapsed=" + ticks);
            if (!ok) {
                getLogger().info("WORLD_TRIAL_DONE portal FAIL");
                return;
            }
            // 已确认两地自然卸载。现在才重新载入核查，不能把读档出现的实体当成又穿了一次门。
            reading = true;
            for (var site : stations) {
                site.hold(true);
                site.later(site::verify);
            }
        }, 5, 5);
    }

    private final class Station {
        private final World world;
        private final ServerLevel level;
        private final BlockPos gate;
        private final BlockPos hopper;
        private final Material sender;
        private final Set<UUID> sent = ConcurrentHashMap.newKeySet();
        private final Set<UUID> received = ConcurrentHashMap.newKeySet();
        private volatile int delivered;
        private volatile boolean afterExpiry;

        Station(World world, BlockPos gate, Material sender) {
            this.world = world;
            this.level = ((CraftWorld) world).getHandle();
            this.gate = gate;
            this.hopper = gate.east(4);
            this.sender = sender;
        }

        void hold(boolean enabled) {
            world.setChunkForceLoaded(gate.getX() >> 4, gate.getZ() >> 4, enabled);
            require(world.isChunkForceLoaded(gate.getX() >> 4, gate.getZ() >> 4) == enabled);
        }

        void later(Runnable action) {
            Bukkit.getRegionScheduler().runDelayed(PortalTrial.this, world, gate.getX() >> 4, gate.getZ() >> 4,
                    task -> action.run(), 20);
        }

        boolean loaded() {
            return level.moonrise$getChunkTaskScheduler().chunkHolderManager
                    .getChunkHolder(gate.getX() >> 4, gate.getZ() >> 4) != null;
        }

        void build() {
            for (int x = -2; x <= 5; x++) {
                for (int z = -3; z <= 2; z++) {
                    for (int y = -2; y <= 4; y++) {
                        boolean wall = x == -2 || x == 5 || z == -3 || z == 2 || y == -2 || y == 4;
                        boolean frame = z == 0 && x >= -1 && x <= 2 && y >= -1 && y <= 3
                                && (x == -1 || x == 2 || y == -1 || y == 3);
                        level.setBlock(gate.offset(x, y, z), (frame ? Blocks.OBSIDIAN :
                                wall ? Blocks.GLASS : Blocks.AIR).defaultBlockState(), 2);
                    }
                }
            }
            level.setBlockAndUpdate(gate, Blocks.FIRE.defaultBlockState());
            require(level.getBlockState(gate).is(Blocks.NETHER_PORTAL));
            level.setBlockAndUpdate(gate.north(), Blocks.DROPPER.defaultBlockState()
                    .setValue(DispenserBlock.FACING, Direction.SOUTH));
            ((Container) level.getBlockEntity(gate.north())).setItem(0, new ItemStack(
                    sender == Material.DIAMOND ? Items.DIAMOND : Items.EMERALD, 4));
            level.setBlockAndUpdate(hopper.below(), Blocks.BARREL.defaultBlockState());
            level.setBlockAndUpdate(hopper, Blocks.HOPPER.defaultBlockState());
            if (ready.incrementAndGet() == 2) {
                for (var site : stations) site.later(() ->
                        ((Container) site.level.getBlockEntity(site.hopper)).setItem(0, new ItemStack(Items.IRON_INGOT, 64)));
                monitor();
            }
        }

        void pulse() {
            // 以每端实际搬运的次数驱动供电，区块停摆就无法再触发投掷器。
            int stored = ((Container) level.getBlockEntity(hopper.below())).getItem(0).getCount();
            // 官方 Folia 在事件期间暂时把源格数量缩成单次搬运量，计时只读取已落入木桶的物品。
            // 两个格子的真实数量留到停机卸载后核对。
            require(stored == delivered && stored < 64);
            if (stored % 18 == 0) {
                getLogger().info("WORLD_TRIAL pulse=" + sender + " stored=" + stored + " at=" + System.nanoTime()
                        + " released=" + released + " elapsed=" + elapsed.get());
            }
            if (stored % 18 == 0 || stored % 18 == 1) {
                level.setBlockAndUpdate(gate.north(2), (stored % 18 == 0 ? Blocks.REDSTONE_BLOCK : Blocks.AIR).defaultBlockState());
            }
            if (released && elapsed.get() > 310 && stored >= 42) afterExpiry = true;
            delivered = stored + 1;
        }

        void verify() {
            require(((Container) level.getBlockEntity(hopper)).isEmpty());
            require(((Container) level.getBlockEntity(gate.north())).isEmpty());
            var barrel = (Container) level.getBlockEntity(hopper.below());
            require(barrel.getItem(0).is(Items.IRON_INGOT) && barrel.getItem(0).getCount() == 64);
            for (int i = 1; i < barrel.getContainerSize(); i++) require(barrel.getItem(i).isEmpty());
            var center = new Location(world, gate.getX() + 0.5, gate.getY(), gate.getZ() + 0.5);
            Material expected = sender == Material.EMERALD ? Material.DIAMOND : Material.EMERALD;
            int count = 0;
            for (var drop : world.getNearbyEntitiesByType(Item.class, center, 6)) {
                require(drop.getItemStack().getType() != sender);
                if (drop.getItemStack().getType() == expected) count += drop.getItemStack().getAmount();
            }
            getLogger().info("WORLD_TRIAL reloaded=" + expected + " count=" + count + " iron=64");
            require(count == 4);
            if (checked.incrementAndGet() == 2) {
                getLogger().info("WORLD_TRIAL_DONE portal PASS trips=8 unloaded=2 iron=128");
            }
        }
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalStateException("portal fixture incomplete");
    }
}
