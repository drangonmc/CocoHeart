package cn.hotcoco.cocoheart.verify;

import java.util.EnumMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.BlockFace;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 让保护插件在完全伸出后只拦截第一次收回。第二次正常供电、断电，检查能否恢复。 */
public final class RetractionTrial extends JavaPlugin implements Listener {
    private enum Lane { NORMAL, EMPTY, IRON, SLIME, PLAIN, ADDED }
    private final EnumMap<Lane, Integer> calls = new EnumMap<>(Lane.class);
    private final EnumMap<Lane, Boolean> intact = new EnumMap<>(Lane.class);
    private ServerLevel level;
    private int step;
    private int failures;

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_retraction"));
        level = ((CraftWorld) world).getHandle();
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> {
            world.setChunkForceLoaded(24, 96, true);
            world.setChunkForceLoaded(25, 96, true);
            Bukkit.getRegionScheduler().runAtFixedRate(this, world, 24, 96, task -> {
                for (Lane lane : Lane.values()) tick(lane);
                if (step++ == 52) {
                    task.cancel();
                    getLogger().info("WORLD_TRIAL_DONE retraction " + (failures == 0 ? "PASS" : "FAIL")
                            + " lanes=" + Lane.values().length + " failures=" + failures);
                }
            }, 15, 1);
        }, 3);
    }

    private static BlockPos base(Lane lane) {
        return new BlockPos(398, 75, 1537 + lane.ordinal() * 3);
    }

    @EventHandler
    public void onRetract(BlockPistonRetractEvent event) {
        for (Lane lane : Lane.values()) {
            var block = event.getBlock();
            var pos = base(lane);
            if (block.getX() != pos.getX() || block.getY() != pos.getY() || block.getZ() != pos.getZ()) continue;
            int call = calls.merge(lane, 1, Integer::sum);
            if (call == 1) {
                var moved = event.getBlocks();
                int expected = switch (lane) {
                    case EMPTY, PLAIN -> 0;
                    case SLIME, ADDED -> 2;
                    default -> 1;
                };
                require(moved.size() == expected);
                if (expected > 0) {
                    require(event.getDirection() == BlockFace.WEST && moved.getFirst().getX() == pos.getX() + 2);
                    require(moved.getFirst().getType() == (expected == 2 ? Material.SLIME_BLOCK : Material.IRON_BLOCK));
                }
                intact.put(lane, extended(lane));
                if (lane == Lane.ADDED) {
                    // 插件放行原来的两个方块，但在侧面临时接上了第三块。
                    level.setBlock(pos.east(2).below(), Blocks.DIAMOND_BLOCK.defaultBlockState(), 2);
                } else if (lane != Lane.NORMAL) {
                    event.setCancelled(true);
                }
            }
        }
    }

    private void tick(Lane lane) {
        var pos = base(lane);
        if (step == 0) {
            level.setBlockAndUpdate(pos, (lane == Lane.PLAIN ? Blocks.PISTON : Blocks.STICKY_PISTON)
                    .defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.EAST));
            if (lane == Lane.SLIME || lane == Lane.ADDED) {
                level.setBlockAndUpdate(pos.east(), Blocks.SLIME_BLOCK.defaultBlockState());
                level.setBlockAndUpdate(pos.east().above(), Blocks.GOLD_BLOCK.defaultBlockState());
            } else if (lane != Lane.EMPTY && lane != Lane.PLAIN) {
                level.setBlockAndUpdate(pos.east(), Blocks.IRON_BLOCK.defaultBlockState());
            }
        }
        if (step == 4 || step == 28) level.setBlockAndUpdate(pos.west(), Blocks.REDSTONE_BLOCK.defaultBlockState());
        if (step == 13) require(extended(lane));
        if (step == 14 || step == 40) level.setBlockAndUpdate(pos.west(), Blocks.AIR.defaultBlockState());
        if (step == 24 || step == 52) {
            boolean hold = step == 24 && lane != Lane.NORMAL;
            boolean ok = (hold ? extended(lane) : returned(lane)) && calls.getOrDefault(lane, 0) == (step == 24 ? 1 : 2);
            if (hold) ok &= Boolean.TRUE.equals(intact.get(lane));
            if (hold && lane == Lane.ADDED) {
                ok &= level.getBlockState(pos.east(2).below()).is(Blocks.DIAMOND_BLOCK)
                        && level.getBlockState(pos.east().below()).isAir();
                level.setBlock(pos.east(2).below(), Blocks.AIR.defaultBlockState(), 2);
            }
            if (!ok) failures++;
            getLogger().info("WORLD_TRIAL lane=" + lane + " step=" + step + " calls=" + calls.get(lane)
                    + " intactAtEvent=" + intact.get(lane) + " extended=" + extended(lane)
                    + " returned=" + returned(lane) + " ok=" + ok);
        }
    }

    private boolean extended(Lane lane) {
        var pos = base(lane);
        var state = level.getBlockState(pos);
        return state.is(lane == Lane.PLAIN ? Blocks.PISTON : Blocks.STICKY_PISTON)
                && state.getValue(PistonBaseBlock.EXTENDED) && level.getBlockState(pos.east()).is(Blocks.PISTON_HEAD)
                && cargo(lane, pos.east(2));
    }

    private boolean returned(Lane lane) {
        var pos = base(lane);
        var state = level.getBlockState(pos);
        return state.is(lane == Lane.PLAIN ? Blocks.PISTON : Blocks.STICKY_PISTON)
                && !state.getValue(PistonBaseBlock.EXTENDED) && level.getBlockState(pos.east(2)).isAir()
                && level.getBlockState(pos.east(2).above()).isAir() && cargo(lane, pos.east());
    }

    private boolean cargo(Lane lane, BlockPos pos) {
        return switch (lane) {
            case PLAIN, EMPTY -> level.getBlockState(pos).isAir();
            case SLIME, ADDED -> level.getBlockState(pos).is(Blocks.SLIME_BLOCK)
                    && level.getBlockState(pos.above()).is(Blocks.GOLD_BLOCK);
            default -> level.getBlockState(pos).is(Blocks.IRON_BLOCK);
        };
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalStateException("retraction fixture incomplete");
    }
}
