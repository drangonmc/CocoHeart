package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 一次定位到起点。此后由简化客户端发送连续移动，服务器执行正常移动检查。 */
public final class FlightTrial extends JavaPlugin implements Listener {
    private static final double X = 4096.5;
    private static final double Z = 8192.5;
    private static final int STEPS = 160;
    private final AtomicInteger generated = new AtomicInteger();
    private final long[] arrivals = new long[STEPS];
    private final Set<Long> regions = new HashSet<>();
    private World world;
    private Player pilot;
    private int leg;
    private int steps;
    private int gliding;
    private int missing;
    private int aheadMissing;
    private int initialChunks;
    private int ticks;
    private long previous;
    private long worstGap;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_flight"));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void loaded(ChunkLoadEvent event) {
        if (event.getWorld() == world && event.isNewChunk()) generated.incrementAndGet();
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        require(event.getPlayer().getName().equals("CocoTrial") && pilot == null);
        pilot = event.getPlayer();
        pilot.getScheduler().runDelayed(this, task -> {
            pilot.setInvulnerable(true);
            pilot.getInventory().setChestplate(new ItemStack(Material.ELYTRA));
            var start = new Location(world, X, 310, Z, -90, 0);
            pilot.teleportAsync(start).thenAccept(ok -> {
                if (ok) pilot.getScheduler().runDelayed(this, ignored -> begin(1), null, 60);
                else getLogger().severe("FLIGHT failed to reach start");
            });
        }, null, 10);
    }

    private void begin(int number) {
        leg = number;
        steps = gliding = missing = aheadMissing = ticks = 0;
        initialChunks = generated.get();
        regions.clear();
        worstGap = previous = 0;
        pilot.setGliding(true);
        getLogger().info("FLIGHT_START " + leg);
        pilot.getScheduler().runAtFixedRate(this, task -> {
            long now = System.nanoTime();
            if (previous != 0) worstGap = Math.max(worstGap, now - previous);
            previous = now;
            regions.add(TickRegionScheduler.getCurrentRegion().id);
            require(++ticks < 600 && pilot.isOnline() && pilot.getWorld() == world);
            if (steps < STEPS) return;
            task.cancel();
            double expected = leg == 1 ? X + 320 : X;
            require(Math.abs(pilot.getLocation().getX() - expected) < 0.01 && gliding == STEPS);
            long[] gaps = new long[STEPS - 1];
            for (int i = 1; i < STEPS; i++) gaps[i - 1] = arrivals[i] - arrivals[i - 1];
            Arrays.sort(gaps);
            getLogger().info("FLIGHT_LEG " + leg + " gliding=" + gliding + " generated=" + (generated.get() - initialChunks)
                    + " missing=" + missing + " aheadMissing=" + aheadMissing + " regions=" + regions.size()
                    + " p95Ns=" + gaps[151] + " maxNs=" + gaps[158] + " maxTickGapNs=" + worstGap);
            if (leg == 1) {
                pilot.getScheduler().runDelayed(this, ignored -> begin(2), null, 40);
            } else {
                getLogger().info("FIELD_DONE flight");
            }
        }, null, 1, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void move(PlayerMoveEvent event) {
        if (event.getPlayer() != pilot || leg == 0 || steps >= STEPS || event instanceof PlayerTeleportEvent) return;
        var pos = event.getTo();
        if (Math.abs(pos.getX() - event.getFrom().getX()) < 0.01) return;
        double expected = leg == 1 ? X + 2 * (steps + 1) : X + 320 - 2 * (steps + 1);
        require(Math.abs(pos.getX() - expected) < 0.01 && Math.abs(pos.getZ() - Z) < 0.01);
        arrivals[steps++] = System.nanoTime();
        if (pilot.isGliding()) gliding++;
        int x = pos.getBlockX() >> 4;
        int z = pos.getBlockZ() >> 4;
        if (!pilot.isChunkSent(Chunk.getChunkKey(x, z))) missing++;
        if (!pilot.isChunkSent(Chunk.getChunkKey(x + (leg == 1 ? 1 : -1), z))) aheadMissing++;
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("flight trial incomplete");
    }
}
