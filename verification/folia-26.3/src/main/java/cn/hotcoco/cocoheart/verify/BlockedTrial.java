package cn.hotcoco.cocoheart.verify;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 在专用场地直接推进一千个真实漏斗。记录本线程的分配量与 CPU 时间，不折算成全服耗时。 */
public final class BlockedTrial extends JavaPlugin implements Listener {
    private final HopperBlockEntity[] sources = new HopperBlockEntity[1000];
    private final Container[] targets = new Container[1000];
    private int events;

    @Override
    public void onEnable() {
        World world = Bukkit.getWorlds().getFirst();
        if (!world.getName().equals("cocoheart_trial_blocked") || !"127.0.0.1".equals(Bukkit.getIp())) {
            throw new IllegalStateException("isolated world required");
        }
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            for (int x = 0; x < 2; x++) for (int z = 0; z < 2; z++) world.setChunkForceLoaded(x, z, true);
            Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, setup -> {
                var level = ((CraftWorld) world).getHandle();
                build(level);
                measure(level, false);
                Bukkit.getPluginManager().registerEvents(this, this);
                Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, later -> {
                    measure(level, true);
                    getLogger().info("WORLD_TRIAL_DONE blocked PASS sources=1000");
                }, 8);
            }, 25);
        }, 3);
    }

    private void build(ServerLevel level) {
        for (int i = 0; i < sources.length; ++i) {
            var pos = new BlockPos(i % 32, 80, i / 32);
            level.setBlock(pos.below(), Blocks.BARREL.defaultBlockState(), 2);
            level.setBlock(pos, Blocks.HOPPER.defaultBlockState(), 2);
            var hopper = (HopperBlockEntity) level.getBlockEntity(pos);
            var target = (Container) level.getBlockEntity(pos.below());
            for (int slot = 0; slot < hopper.getContainerSize(); ++slot) hopper.setItem(slot, new ItemStack(Items.DIAMOND, 64));
            for (int slot = 0; slot < target.getContainerSize(); ++slot) target.setItem(slot, new ItemStack(Items.EMERALD, 64));
            sources[i] = hopper;
            targets[i] = target;
        }
    }

    @EventHandler
    public void transfer(InventoryMoveItemEvent event) {
        if (event.getItem().getType() != org.bukkit.Material.DIAMOND) throw new IllegalStateException("item type");
        events++;
    }

    private void measure(ServerLevel level, boolean listener) {
        var bean = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        if (level.getCurrentWorldData().skipHopperEvents == listener) throw new IllegalStateException("unexpected listener mode");
        for (int count : new int[]{64, 63}) {
            for (var target : targets) target.getItem(0).setCount(count);
            repeat(level, 4);
            events = 0;
            long bytes = bean.getCurrentThreadAllocatedBytes();
            long cpu = bean.getCurrentThreadCpuTime();
            repeat(level, 20);
            long nanos = bean.getCurrentThreadCpuTime() - cpu;
            long allocated = bean.getCurrentThreadAllocatedBytes() - bytes;
            if (events != (listener && count == 63 ? 100000 : 0)) throw new IllegalStateException("event count " + events);
            for (int i = 0; i < sources.length; i++) {
                if (sources[i].getItem(0).getCount() != 64 || targets[i].getItem(0).getCount() != count) {
                    throw new IllegalStateException("unexpected transfer");
                }
            }
            getLogger().info("WORLD_TRIAL listener=" + listener + " target=" + count
                    + " ticks=20000 events=" + events + " bytes=" + allocated + " cpuNs=" + nanos);
        }
    }

    private void repeat(ServerLevel level, int ticks) {
        for (int round = 0; round < ticks; ++round) {
            for (var hopper : sources) {
                HopperBlockEntity.pushItemsTick(level, hopper.getBlockPos(), hopper.getBlockState(), hopper);
            }
        }
    }
}
