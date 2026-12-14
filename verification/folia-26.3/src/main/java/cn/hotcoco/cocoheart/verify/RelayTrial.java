package cn.hotcoco.cocoheart.verify;

import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RepeaterBlock;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 脉冲途中释放全部强制加载，再凭存盘的强制加载设置跨重启接力。 */
public final class RelayTrial extends JavaPlugin implements Listener {
    private static final int LANES = 16;
    private final int[] moves = new int[LANES];
    private World world;
    private ServerLevel level;
    private String phase;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        phase = System.getProperty("cocoheart.regionTrial");
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_relay"));
        level = ((CraftWorld) world).getHandle();
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> {
            if ("read".equals(phase)) {
                for (int x = 24; x <= 25; x++) require(world.isChunkForceLoaded(x, 96));
                later(this::check, 185);
            } else {
                hold(true);
                later(this::start, 15);
            }
        }, 4);
    }

    private void hold(boolean value) {
        for (int x = 24; x <= 25; x++) world.setChunkForceLoaded(x, 96, value);
    }

    private void later(Runnable action, long delay) {
        Bukkit.getRegionScheduler().runDelayed(this, world, 24, 96, task -> action.run(), delay);
    }

    private BlockPos origin(int lane) {
        return new BlockPos(385, 75 + 4 * (lane / 4), 1537 + 4 * (lane % 4));
    }

    private void start() {
        for (int lane = 0; lane < LANES; lane++) {
            var base = origin(lane);
            for (int x = 1; x <= 20; x++) {
                level.setBlockAndUpdate(base.east(x).below(), Blocks.STONE.defaultBlockState());
                level.setBlockAndUpdate(base.east(x), Blocks.REPEATER.defaultBlockState()
                        .setValue(RepeaterBlock.FACING, Direction.WEST).setValue(RepeaterBlock.DELAY, 4));
            }
            level.setBlockAndUpdate(base.east(21), Blocks.STICKY_PISTON.defaultBlockState()
                    .setValue(PistonBaseBlock.FACING, Direction.EAST));
            level.setBlockAndUpdate(base.east(22), Blocks.IRON_BLOCK.defaultBlockState());
            level.setBlockAndUpdate(base, Blocks.REDSTONE_BLOCK.defaultBlockState());
        }
        later(() -> {
            for (int lane = 0; lane < LANES; lane++) {
                var base = origin(lane);
                require(level.getBlockState(base.east()).getValue(RepeaterBlock.POWERED));
                require(!level.getBlockState(base.east(20)).getValue(RepeaterBlock.POWERED) && moves[lane] == 0);
            }
            getLogger().info("RELAY_PENDING lanes=16");
            if ("unload".equals(phase)) release();
        }, 25);
    }

    private void release() {
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            hold(false);
            var holders = level.moonrise$getChunkTaskScheduler().chunkHolderManager;
            var polls = new AtomicInteger();
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
                require(polls.incrementAndGet() < 240);
                if (holders.getChunkHolder(24, 96) != null || holders.getChunkHolder(25, 96) != null) return;
                task.cancel();
                getLogger().info("RELAY_UNLOADED both");
                hold(true);
                later(this::check, 185);
            }, 2, 2);
        });
    }

    @EventHandler
    public void extend(BlockPistonExtendEvent event) {
        var b = event.getBlock();
        for (int lane = 0; lane < LANES; lane++) {
            if (origin(lane).east(21).equals(new BlockPos(b.getX(), b.getY(), b.getZ()))) moves[lane]++;
        }
    }

    private void check() {
        for (int lane = 0; lane < LANES; lane++) {
            var base = origin(lane);
            require(moves[lane] == 1 && level.getBlockState(base.east(22)).is(Blocks.PISTON_HEAD)
                    && level.getBlockState(base.east(23)).is(Blocks.IRON_BLOCK));
            for (int i = 1; i <= 20; i++) require(level.getBlockState(base.east(i)).getValue(RepeaterBlock.POWERED));
        }
        getLogger().info("RELAY_OK lanes=16 repeaters=320 pushes=16 world=" + world.getUID());
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("relay check failed");
    }
}
