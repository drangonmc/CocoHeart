package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 两只双箱均跨过区块边界。进货与出货都调用游戏自己的漏斗，不直接调用交接方法。 */
public final class DoubleHopperTrial extends JavaPlugin {
    private static final BlockPos HOPPER = new BlockPos(399, 78, 1541);
    private static final BlockPos SOURCE = HOPPER.above();
    private static final BlockPos TARGET = HOPPER.south();
    private int waiting;

    @Override public void onEnable() {
        var world = Bukkit.getWorld("cocoheart_trial_double_hopper");
        String step = System.getProperty("cocoheart.regionTrial", "");
        require(world != null && Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist()
                && List.of("recover-seed", "recover-source", "recover-target", "recover-read", "recover-repeat").contains(step),
                "isolated trial required");
        var level = ((CraftWorld) world).getHandle();
        Bukkit.getGlobalRegionScheduler().runDelayed(this, action -> {
            world.setChunkForceLoaded(24, 96, true);
            world.setChunkForceLoaded(25, 96, true);
            Bukkit.getRegionScheduler().runAtFixedRate(this, world, 24, 96, task -> {
                require(++waiting < 500, "chunks not ready");
                for (int x : new int[]{24, 25}) {
                    if (!Bukkit.isOwnedByCurrentRegion(world, x, 96)
                            || !level.isPositionTickingWithEntitiesLoaded(ChunkPos.pack(x, 96))) return;
                }
                if (waiting < 15) return;
                task.cancel();
                run(level, step);
            }, 1, 1);
        }, 2);
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException(reason);
    }

    private static void build(ServerLevel level, BlockPos left, Direction direction) {
        var state = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, direction);
        boolean north = direction == Direction.NORTH;
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        level.setBlock(left, state.setValue(ChestBlock.TYPE, north ? ChestType.LEFT : ChestType.RIGHT), flags);
        level.setBlock(left.east(), state.setValue(ChestBlock.TYPE, north ? ChestType.RIGHT : ChestType.LEFT), flags);
    }

    private static Container pair(ServerLevel level, BlockPos left) {
        var storage = ChestBlock.getContainer((ChestBlock) Blocks.CHEST, level.getBlockState(left), level, left, true);
        require(storage instanceof CompoundContainer && storage.getContainerSize() == 54, "double chest");
        return storage;
    }

    private static void check(ServerLevel level, int source, int hopper, int target) {
        Container from = pair(level, SOURCE), into = pair(level, TARGET);
        Container middle = (Container) level.getBlockEntity(HOPPER);
        require(((CompoundContainer) from).container1 == level.getBlockEntity(SOURCE.east())
                && ((CompoundContainer) into).container1 == level.getBlockEntity(TARGET), "container order");
        for (int i = 0; i < 54; i++) {
            item(from.getItem(i), i == 0 ? source : 0);
            item(into.getItem(i), i == 0 ? target : 0);
        }
        for (int i = 0; i < 5; i++) item(middle.getItem(i), i == 0 ? hopper : 0);
    }

    private static void item(ItemStack stack, int count) {
        require(count == 0 ? stack.isEmpty() : stack.is(Items.DIAMOND) && stack.getCount() == count, "wrong slot");
    }

    private void run(ServerLevel level, String step) {
        if (step.equals("recover-seed")) {
            build(level, SOURCE, Direction.NORTH);
            build(level, TARGET, Direction.SOUTH);
            level.setBlockAndUpdate(HOPPER, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.SOUTH));
            ((HopperBlockEntity) level.getBlockEntity(HOPPER)).setCooldown(1_000_000);
            pair(level, SOURCE).setItem(0, new ItemStack(Items.DIAMOND, 16));
            pair(level, SOURCE).setChanged();
            check(level, 16, 0, 0);
        } else if (step.equals("recover-source") || step.equals("recover-target")) {
            check(level, 16, 0, 0);
            var hopper = (HopperBlockEntity) level.getBlockEntity(HOPPER);
            for (int i = 0; i < 17; i++) {
                hopper.setCooldown(0);
                HopperBlockEntity.pushItemsTick(level, HOPPER, hopper.getBlockState(), hopper);
                hopper.setCooldown(1_000_000);
                check(level, Math.max(15 - i, 0), i == 16 ? 0 : 1, i);
            }
            int saved = step.equals("recover-source") ? 25 : 24;
            level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(saved, 96).save(false);
            MoonriseRegionFileIO.flush(level);
            int src = disk(level, SOURCE.east()), dst = disk(level, TARGET);
            require(src == (saved == 25 ? 0 : 16) && dst == (saved == 24 ? 16 : 0)
                    && disk(level, HOPPER) == 0 && disk(level, SOURCE) == 0 && disk(level, TARGET.east()) == 0,
                    "one side not confirmed");
            getLogger().info("DOUBLE_DISK " + saved + " " + src + " " + dst);
        } else {
            check(level, 0, 0, 16);
        }
        getLogger().info("DOUBLE_OK " + step + " slots=113");
    }

    private static int disk(ServerLevel level, BlockPos point) {
        try {
            var io = MoonriseRegionFileIO.getControllerFor(level, MoonriseRegionFileIO.RegionFileType.CHUNK_DATA);
            var data = io.getCache().read(new ChunkPos(point.getX() >> 4, point.getZ() >> 4));
            for (var raw : data.getList("block_entities").orElseThrow()) {
                CompoundTag be = (CompoundTag) raw;
                if (be.getIntOr("x", 0) != point.getX() || be.getIntOr("y", 0) != point.getY()
                        || be.getIntOr("z", 0) != point.getZ()) continue;
                var contents = be.getList("Items").orElseThrow();
                if (contents.isEmpty()) return 0;
                var stack = contents.getCompound(0).orElseThrow();
                require(contents.size() == 1 && stack.getIntOr("Slot", -1) == 0
                        && stack.getStringOr("id", "").equals("minecraft:diamond"), "wrong disk slot");
                return stack.getInt("count").orElseThrow();
            }
            throw new IllegalStateException("disk container missing");
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
