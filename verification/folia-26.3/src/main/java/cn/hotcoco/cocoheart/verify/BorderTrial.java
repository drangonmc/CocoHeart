package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.WorldBorder;
import org.bukkit.craftbukkit.CraftWorldBorder;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 两名角色在不同地区共用同一份虚拟边界，同时跟踪由全局线程推进的普通世界边界。 */
public final class BorderTrial extends JavaPlugin implements Listener {
    private WorldBorder shared;
    private WorldBorder world;
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final AtomicInteger attached = new AtomicInteger();
    private final AtomicInteger detached = new AtomicInteger();
    private volatile int phase;
    private int finished;

    @Override public void onEnable() {
        var trial = Bukkit.getWorld("cocoheart_trial_border");
        require(Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist() && trial != null, "isolated world");
        world = trial.getWorldBorder();
        shared = Bukkit.createWorldBorder();
        shared.setSize(24000);
        world.setSize(24000);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
            if (attached.get() != 2 || phase != 0) return;
            require(regions.size() == 2, "players are in same region");
            task.cancel();
            phase = 1;
            shared.changeSize(12000, 240);
            world.changeSize(12000, 240);
            Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> measure(), 60);
        }, 1, 1);
    }

    @EventHandler public void joined(PlayerJoinEvent event) {
        var p = event.getPlayer();
        require(Set.of("CocoWest", "CocoEast").contains(p.getName()), "actor");
        p.setInvulnerable(true);
        int x = p.getName().equals("CocoWest") ? -2048 : 2048;
        p.getScheduler().runDelayed(this, task -> p.teleportAsync(new Location(p.getWorld(), x + .5, -60, 8.5)).thenAccept(ok -> {
            require(ok, "travel");
            p.getScheduler().runDelayed(this, later -> {
                require(Bukkit.isOwnedByCurrentRegion(p), "owner");
                regions.add(TickRegionScheduler.getCurrentRegion().id);
                // 错开两个监听登记，试验只比较共用后的推进次数。
                p.setWorldBorder(shared);
                require(p.getWorldBorder() == shared, "border not shared");
                attached.incrementAndGet();
                p.getScheduler().runAtFixedRate(this, task2 -> {
                    if (phase < 2) return;
                    task2.cancel();
                    p.setWorldBorder(null);
                    require(p.getWorldBorder() == null, "not cleared");
                    detached.incrementAndGet();
                }, null, 1, 1);
            }, null, x < 0 ? 15 : 34);
        }), null, 8);
    }

    private int left(WorldBorder border) {
        return (int) ((CraftWorldBorder) border).getHandle().getLerpTime();
    }

    @EventHandler public void done(io.papermc.paper.event.world.border.WorldBorderBoundsChangeFinishEvent event) {
        if (event.getWorldBorder() == world && phase == 2 && event.getNewSize() == 16000) {
            finished++;
            world.setSize(19000);
        }
    }

    private void measure() {
        int personal = left(shared);
        int normal = left(world);
        getLogger().info("WORLD_TRIAL border regions=" + regions.size() + " after=60 personal=" + personal
                + " world=" + normal + " size=" + shared.getSize());
        phase = 2;
        world.changeSize(16000, 4);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, first -> {
            require(detached.get() == 2, "detach");
            int idle = left(shared);
            Bukkit.getGlobalRegionScheduler().runDelayed(this, second -> {
                boolean stopped = idle == left(shared);
                getLogger().info("WORLD_TRIAL border finished=" + finished + " finalSize=" + world.getSize());
                boolean pass = Math.abs(normal - 180) <= 1 && Math.abs(personal - normal) <= 1 && stopped
                        && finished == 1 && world.getSize() == 19000;
                getLogger().info("WORLD_TRIAL_DONE border " + (pass ? "PASS" : "FAIL") + " detached=" + stopped);
            }, 30);
        }, 10);
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }
}
