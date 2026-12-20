package cn.hotcoco.cocoheart.verify;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent.RespawnReason;
import org.bukkit.plugin.java.JavaPlugin;

/** 一名回环角色先按插件指定的强制点重生，再用两次普通重生，最后重新开服查看原方块。 */
public final class AnchorTrial extends JavaPlugin implements Listener {
    private static final BlockPos POINT = new BlockPos(8, 96, 8);
    private static final List<Integer> EXPECTED = List.of(2, 1, 0);
    private int deaths;
    private boolean matched = true;
    private boolean read;
    private World nether;

    @Override public void onEnable() {
        require(Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist()
                && Bukkit.getWorld("cocoheart_trial_anchor") != null, "only isolated world");
        nether = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.NETHER).findFirst().orElseThrow();
        read = "anchor-read".equals(System.getProperty("cocoheart.regionTrial"));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler public void death(PlayerDeathEvent event) {
        require("CocoTrial".equals(event.getEntity().getName()), "unexpected death");
        deaths++;
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        Player user = event.getPlayer();
        require("CocoTrial".equals(user.getName()), "actor");
        user.setInvulnerable(true);
        user.getScheduler().runDelayed(this, tick -> user.teleportAsync(new Location(nether, 11.5, 96, 8.5))
                .thenAccept(ok -> {
                    require(ok, "travel");
                    user.getScheduler().runDelayed(this, task -> start(user), null, 8);
                }), null, 6);
    }

    private void start(Player user) {
        ServerLevel level = ((CraftPlayer) user).getHandle().level();
        require(user.getWorld() == nether && Bukkit.isOwnedByCurrentRegion(user)
                && Bukkit.isOwnedByCurrentRegion(nether, 0, 0) && RespawnAnchorBlock.canSetSpawn(level, POINT), "anchor world");
        if (read) {
            int charges = level.getBlockState(POINT).getValue(RespawnAnchorBlock.CHARGE);
            getLogger().info("ANCHOR_READ charges=" + charges);
            getLogger().info("ANCHOR_DONE read " + (charges == 0 ? "PASS" : "FAIL"));
            return;
        }
        for (int x = 4; x < 14; x++) {
            for (int z = 4; z < 13; z++) {
                for (int y = 95; y <= 100; y++) {
                    var block = y == 95 ? Blocks.STONE : Blocks.AIR;
                    level.setBlock(new BlockPos(x, y, z), block.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }
        }
        level.setBlockAndUpdate(POINT, Blocks.RESPAWN_ANCHOR.defaultBlockState().setValue(RespawnAnchorBlock.CHARGE, 2));
        attempt(user, 0);
    }

    private void attempt(Player user, int index) {
        boolean forced = index == 0;
        user.setRespawnLocation(new Location(nether, POINT.getX(), POINT.getY(), POINT.getZ()), forced);
        var handle = ((CraftPlayer) user).getHandle();
        require(handle.getRespawnConfig() != null && handle.getRespawnConfig().forced() == forced, "spawn settings");
        user.setInvulnerable(false);
        user.setHealth(0.0);
        require(!handle.isAlive() && deaths == index + 1, "death did not occur");
        handle.respawn(returned -> {
            var player = returned.getBukkitEntity();
            require(Bukkit.isOwnedByCurrentRegion(player) && player.getWorld() == nether && returned.isAlive()
                    && returned.blockPosition().distSqr(POINT) <= 6.0, "respawn destination");
            player.setInvulnerable(true);
            int value = returned.level().getBlockState(POINT).getValue(RespawnAnchorBlock.CHARGE);
            matched &= value == EXPECTED.get(index);
            getLogger().info("ANCHOR_RESPAWN index=" + index + " forced=" + forced + " charge=" + value + " deaths=" + deaths);
            player.getScheduler().runDelayed(this, task -> {
                if (index == 2) {
                    getLogger().info("ANCHOR_DONE seed " + (matched && deaths == 3 ? "PASS" : "FAIL"));
                } else {
                    attempt(player, index + 1);
                }
            }, null, 20);
        }, RespawnReason.DEATH);
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
