package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 由旧版注册表取状态，只交给实体保存。受检区块的地形和物品不放入日历。 */
public final class DisplayProbe extends JavaPlugin {
    private static final String KEY = "hotcocodaily:calendar";
    private static final AABB HERE = new AABB(1, 50, 1, 15, 100, 15);
    private String kind;
    private String phase;
    private int elapsed;
    private int active;

    @Override public void onEnable() {
        var world = Bukkit.getWorld("cocoheart_trial_calendar");
        phase = System.getProperty("probe.phase", "");
        require(world != null && "127.0.0.1".equals(Bukkit.getIp()) && Bukkit.hasWhitelist(), "isolated world");
        require(Set.of("seed", "read-old", "rewrite", "again").contains(phase), "phase");
        try {
            kind = Files.readString(Path.of("display-kind.trial")).strip();
        } catch (java.io.IOException failed) {
            throw new IllegalStateException("missing trial", failed);
        }
        require(Set.of("display", "cart", "ender", "falling", "plain").contains(kind), "kind");
        var level = ((CraftWorld) world).getHandle();
        Bukkit.getGlobalRegionScheduler().runDelayed(this, once -> {
            world.setChunkForceLoaded(0, 0, true);
            Bukkit.getRegionScheduler().runAtFixedRate(this, world, 0, 0, task -> {
                require(++elapsed <= 600 && Bukkit.isOwnedByCurrentRegion(world, 0, 0), "chunk unavailable");
                if (!level.isPositionTickingWithEntitiesLoaded(ChunkPos.pack(0, 0))) return;
                if (++active == 10 && phase.equals("seed")) seed(level);
                if (active == 15 && phase.equals("rewrite")) {
                    level.setBlockAndUpdate(new BlockPos(8, 65, 7), Blocks.STONE.defaultBlockState());
                }
                if (active == 30) {
                    task.cancel();
                    observe(level);
                    getLogger().info("CALENDAR_DONE " + phase);
                }
            }, 1, 1);
        }, 2);
    }

    private static void require(boolean valid, String reason) {
        if (!valid) throw new IllegalStateException(reason);
    }

    private static BlockState control() {
        return Blocks.OAK_LOG.defaultBlockState().setValue(RotatedPillarBlock.AXIS, Direction.Axis.X);
    }

    private BlockState state(String target) {
        if (!kind.equals(target)) return control();
        var block = BuiltInRegistries.BLOCK.getValue(Identifier.parse(KEY));
        require(block != null && block != Blocks.AIR, "legacy registry");
        return block.defaultBlockState();
    }

    private void spawn(ServerLevel level, Entity entity, int x) {
        entity.setPos(x + .5, 76, 8.5);
        entity.setNoGravity(true);
        entity.getBukkitEntity().setInvulnerable(true);
        entity.setSilent(true);
        require(level.addFreshEntity(entity), "spawn " + x);
    }

    private void seed(ServerLevel level) {
        var display = EntityTypes.BLOCK_DISPLAY.create(level, EntitySpawnReason.COMMAND);
        display.setBlockState(state("display"));
        spawn(level, display, 3);
        var cart = EntityTypes.MINECART.create(level, EntitySpawnReason.COMMAND);
        cart.setCustomDisplayBlockState(Optional.of(state("cart")));
        spawn(level, cart, 6);
        var ender = EntityTypes.ENDERMAN.create(level, EntitySpawnReason.COMMAND);
        ender.setNoAi(true);
        ender.setPersistenceRequired();
        ender.setCarriedBlock(state("ender"));
        spawn(level, ender, 9);
        spawn(level, new FallingBlockEntity(level, 12.5, 76, 8.5, state("falling")), 12);
    }

    private static <T> T single(List<? extends T> found) {
        require(found.size() == 1, "expected one local entity, got " + found.size());
        return found.getFirst();
    }

    private static String label(BlockState state) {
        if (state == null) return "empty";
        if (state.equals(control())) return "log";
        if (state.isAir()) return "air";
        if (state.is(Blocks.SAND)) return "sand";
        if (KEY.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString())) return "calendar";
        return "other";
    }

    private void observe(ServerLevel level) {
        var display = single(level.getEntities(EntityTypes.BLOCK_DISPLAY, HERE, entity -> true));
        var cart = single(level.getEntities(EntityTypes.MINECART, HERE, entity -> true));
        var ender = single(level.getEntities(EntityTypes.ENDERMAN, HERE, entity -> true));
        var falling = single(level.getEntities(EntityTypes.FALLING_BLOCK, HERE, entity -> true));
        getLogger().info("DISPLAY_STATE " + phase + " " + label(display.getBlockState()) + " "
                + label(cart.getDisplayBlockState()) + " " + label(ender.getCarriedBlock()) + " "
                + label(falling.getBlockState()));
    }
}
