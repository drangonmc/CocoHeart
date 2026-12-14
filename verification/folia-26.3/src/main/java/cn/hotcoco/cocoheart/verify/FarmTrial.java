package cn.hotcoco.cocoheart.verify;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 仅搭建、供电和观察。不主动生成铁傀儡或塔内怪物，不代替漏斗搬运。 */
public final class FarmTrial extends JavaPlugin implements Listener {
    private static final int X = 392, Y = 100, Z = 1544;
    private final List<Villager> villagers = new ArrayList<>();
    private World world;
    private ServerLevel level;
    private Player player;
    private boolean scared;
    private int tick;
    private int natural;
    private boolean water;
    private int golems;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_farm"));
        level = ((CraftWorld) world).getHandle();
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            world.setTime(18000);
            for (int x = 23; x <= 25; x++) {
                for (int z = 95; z <= 98; z++) world.setChunkForceLoaded(x, z, true);
            }
        }, 2);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        require(event.getPlayer().getName().equals("CocoTrial") && player == null);
        player = event.getPlayer();
        player.getScheduler().runDelayed(this, task -> {
            player.setInvulnerable(true);
            player.setAllowFlight(true);
            player.setFlying(true);
            player.teleportAsync(at(0, -10)).thenAccept(ok -> {
                if (ok) player.getScheduler().runDelayed(this, ignored -> prepare(), null, 12);
                else getLogger().severe("PLAYER_TRIAL_TELEPORT_FAILED");
            });
        }, null, 20);
    }

    private Location at(int x, int z) {
        return new Location(world, X + x + 0.5, Y, Z + z + 0.5);
    }

    private void prepare() {
        var blocks = level.registryAccess().lookupOrThrow(Registries.BLOCK);
        try (var reader = new BufferedReader(new InputStreamReader(getResource("farm.txt"), StandardCharsets.UTF_8))) {
            for (String line : reader.lines().toList()) {
                var f = line.split(" ");
                BlockPos pos = new BlockPos(Integer.parseInt(f[0]), Integer.parseInt(f[1]), Integer.parseInt(f[2]));
                require(Bukkit.isOwnedByCurrentRegion(world, pos.getX() >> 4, pos.getZ() >> 4));
                var state = BlockStateParser.parseForBlock(blocks, f[3], false).blockState();
                int flags = f[3].startsWith("red_bed") ? Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE : Block.UPDATE_ALL;
                level.setBlock(pos, state, flags);
            }
        } catch (IOException | CommandSyntaxException ex) {
            throw new IllegalStateException(ex);
        }
        for (int dx = -8; dx <= 8; dx++) {
            var dispenser = (Container) level.getBlockEntity(new BlockPos(X + dx, Y, Z + 16));
            dispenser.setItem(0, Items.WATER_BUCKET.getDefaultInstance());
        }
        for (int dx = -3; dx <= -1; dx++) {
            villagers.add(world.spawn(at(dx, 0), Villager.class, Villager::setAdult));
        }
        player.getScheduler().runAtFixedRate(this, task -> {
            tick++;
            if (!scared && villagers.stream().allMatch(Villager::isSleeping)) {
                scared = true;
                getLogger().info("WORLD_TRIAL slept=3 tick=" + tick);
                world.spawn(at(-2, 3), Zombie.class, zombie -> {
                    zombie.setAI(false);
                    zombie.setPersistenceRequired(true);
                });
            }
            if (tick >= 120 && tick < 1500 && (tick % 120 == 0 || tick % 120 == 8)) {
                var power = tick % 120 == 0 ? Blocks.REDSTONE_BLOCK : Blocks.AIR;
                for (int x = -8; x <= 8; x++) {
                    level.setBlockAndUpdate(new BlockPos(X + x, Y, Z + 15), power.defaultBlockState());
                }
            }
            if (tick > 124 && level.getBlockState(new BlockPos(X, Y, Z + 17)).is(Blocks.WATER)) water = true;
            if (tick % 100 == 0 && observe()) task.cancel();
        }, null, 1, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void spawn(CreatureSpawnEvent event) {
        if (event.getLocation().getWorld() != world) return;
        int x = event.getLocation().getBlockX() - X;
        int y = event.getLocation().getBlockY() - Y;
        int z = event.getLocation().getBlockZ() - Z;
        if (event.getEntity() instanceof Monster && event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL
                && Math.abs(x) <= 8 && z >= 17 && z <= 24 && y == 0) natural++;
        if (event.getEntity() instanceof IronGolem && event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.VILLAGE_DEFENSE
                && Math.abs(x) <= 10 && Math.abs(z) <= 10) {
            golems++;
            getLogger().info("WORLD_TRIAL golem x=" + x + " y=" + y + " z=" + z);
        }
    }

    private boolean observe() {
        int iron = 0;
        int loot = 0;
        for (int x = 2; x <= 3; x++) {
            for (int z = -5; z <= 5; z++) iron += contents(x, -4, z, true);
        }
        for (int x = -8; x <= 8; x++) {
            for (int z = 25; z <= 26; z++) loot += contents(x, -31, z, false);
        }
        getLogger().info("WORLD_TRIAL tick=" + tick + " beds=" + villagers.stream().filter(Villager::isSleeping).count()
                + " golems=" + golems + " natural=" + natural + " water=" + water + " iron=" + iron + " loot=" + loot);
        boolean pass = water && scared && golems > 0 && natural > 0 && iron > 0 && loot > 0;
        if (!pass && tick < 1500) return false;
        getLogger().info("WORLD_TRIAL_DONE farm " + (pass ? "PASS" : "FAIL") + " iron=" + iron + " loot=" + loot);
        return true;
    }

    private int contents(int x, int y, int z, boolean iron) {
        var barrel = (Container) level.getBlockEntity(new BlockPos(X + x, Y + y, Z + z));
        int total = 0;
        for (int slot = 0; slot < barrel.getContainerSize(); slot++) {
            var item = barrel.getItem(slot);
            if (iron ? item.is(Items.IRON_INGOT) : item.is(Items.ROTTEN_FLESH) || item.is(Items.BONE)
                    || item.is(Items.ARROW) || item.is(Items.GUNPOWDER) || item.is(Items.STRING)) {
                total += item.getCount();
            }
        }
        return total;
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalStateException("farm fixture incomplete");
    }
}
