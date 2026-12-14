package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 两台真实黏性活塞在各自地区开始动作后，再载入中间区块。 */
public final class PistonHandoffTrial extends JavaPlugin {
    private static final int Z = 96;
    private static final int WEST = -40;
    private static final int EAST = 40;
    private final AtomicInteger extended = new AtomicInteger();
    private final AtomicInteger merged = new AtomicInteger();
    private final AtomicInteger readyToSplit = new AtomicInteger();
    private final AtomicInteger finished = new AtomicInteger();
    private final Site west = new Site(WEST, "west");
    private final Site east = new Site(EAST, "east");
    private World world;
    private ServerLevel level;
    private volatile boolean connecting;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        if (!"127.0.0.1".equals(Bukkit.getIp())
                || !"cocoheart_trial_piston".equals(world.getName())) {
            throw new IllegalStateException("expected isolated piston trial");
        }
        level = ((CraftWorld) world).getHandle();
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            for (Site site : List.of(west, east)) {
                world.setChunkForceLoaded(site.chunkX, Z, true);
                world.setChunkForceLoaded(site.chunkX + 1, Z, true);
                Bukkit.getRegionScheduler().runDelayed(this, world, site.chunkX, Z, ignored -> site.begin(), 8);
            }
        }, 3);
    }

    private void connect() {
        if (connecting) {
            return;
        }
        connecting = true;
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            for (int x = -32; x <= 32; x += 8) {
                world.setChunkForceLoaded(x, Z, true);
            }
            getLogger().info("WORLD_TRIAL bridge loaded");
        });
    }

    private void disconnect() {
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            for (int x = -32; x <= 32; x += 8) {
                world.setChunkForceLoaded(x, Z, false);
            }
        });
    }

    private static void require(boolean condition, String reason) {
        if (!condition) {
            throw new IllegalStateException(reason);
        }
    }

    private final class Site {
        private final int chunkX;
        private final String name;
        private final BlockPos piston;
        private final BlockPos power;
        private final BlockPos cargo;
        private int step;
        private int extensions;
        private int retractions;
        private int boundaryPushes;
        private boolean wasExtended;
        private boolean observedMerge;
        private long originalRegion;
        private long mergedRegion;
        private long splitRegion;
        private int splitWait;
        private int mergedAt;

        Site(int chunkX, String name) {
            this.chunkX = chunkX;
            this.name = name;
            this.piston = new BlockPos(chunkX * 16 + 14, 75, Z * 16 + 8);
            this.power = this.piston.west();
            this.cargo = this.piston.east();
        }

        void begin() {
            originalRegion = TickRegionScheduler.getCurrentRegion().id;
            level.setBlockAndUpdate(piston.below(), Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(power, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(cargo, Blocks.IRON_BLOCK.defaultBlockState());
            level.setBlockAndUpdate(cargo.east(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(piston, Blocks.STICKY_PISTON.defaultBlockState()
                    .setValue(PistonBaseBlock.FACING, net.minecraft.core.Direction.EAST));
            require(!extended(), name + " started extended");
            Bukkit.getRegionScheduler().runAtFixedRate(PistonHandoffTrial.this, world,
                    piston.getX() >> 4, piston.getZ() >> 4, task -> tick(task), 1, 1);
        }

        private void tick(io.papermc.paper.threadedregions.scheduler.ScheduledTask task) {
            if (step == 125) {
                require(++splitWait <= 600, "did not observe a real split");
                if (Bukkit.isOwnedByCurrentRegion(world, chunkX == WEST ? EAST : WEST, Z)) return;
                splitRegion = TickRegionScheduler.getCurrentRegion().id;
                getLogger().info("WORLD_TRIAL " + name + " initial=" + originalRegion + " merged=" + mergedRegion
                        + " mergedAt=" + mergedAt + " split=" + splitRegion);
            }
            if (step == 20 || step == 80 || step == 130) {
                level.setBlockAndUpdate(power, Blocks.REDSTONE_BLOCK.defaultBlockState());
            } else if (step == 48 || step == 108 || step == 158) {
                level.setBlockAndUpdate(power, Blocks.STONE.defaultBlockState());
            }

            boolean nowExtended = extended();
            if (nowExtended && !wasExtended) {
                extensions++;
                if (extensions == 1 && extended.incrementAndGet() == 2) {
                    connect();
                }
            } else if (!nowExtended && wasExtended) {
                retractions++;
            }
            wasExtended = nowExtended;

            int remotePistonX = (chunkX == WEST ? EAST : WEST) * 16 + 14;
            if (connecting && !observedMerge
                    && Bukkit.isOwnedByCurrentRegion(world, remotePistonX >> 4, Z)) {
                observedMerge = true;
                mergedAt = step;
                mergedRegion = TickRegionScheduler.getCurrentRegion().id;
                if (merged.incrementAndGet() == 2) {
                    getLogger().info("WORLD_TRIAL both pistons now share a region");
                }
            }

            if (step == 30 || step == 90 || step == 140) {
                require(nowExtended && level.getBlockState(cargo).is(Blocks.PISTON_HEAD)
                                && level.getBlockState(cargo.east()).is(Blocks.IRON_BLOCK),
                        name + " failed to push iron across the chunk boundary");
                boundaryPushes++;
            }

            if (step == 62 || step == 122 || step == 172) {
                require(!nowExtended && extensions == retractions && cargo().is(Blocks.IRON_BLOCK)
                                && level.getBlockState(cargo.east()).isAir(),
                        name + " failed a complete push and pull");
                getLogger().info("WORLD_TRIAL " + name + " cycle=" + boundaryPushes
                        + " extended=" + extensions + " retracted=" + retractions
                        + " boundaryPushes=" + boundaryPushes);
            }

            if (step == 124) {
                require(observedMerge && mergedAt < 48 && extensions == 2 && retractions == 2 && boundaryPushes == 2,
                        name + " lost or duplicated a piston action");
                if (readyToSplit.incrementAndGet() == 2) disconnect();
            }
            if (step == 174) {
                require(extensions == 3 && retractions == 3 && boundaryPushes == 3, name + " failed after split");
                if (finished.incrementAndGet() == 2) {
                    require(west.mergedRegion == east.mergedRegion
                                    && west.originalRegion != east.originalRegion && west.splitRegion != east.splitRegion,
                            "the independent regions did not merge");
                    getLogger().info("WORLD_TRIAL_DONE piston PASS cycles=6 extensions=6 retractions=6");
                }
                task.cancel();
            }
            step++;
        }

        private boolean extended() {
            return level.getBlockState(piston).is(Blocks.STICKY_PISTON)
                    && level.getBlockState(piston).getValue(PistonBaseBlock.EXTENDED);
        }

        private net.minecraft.world.level.block.state.BlockState cargo() {
            return level.getBlockState(cargo);
        }
    }
}
