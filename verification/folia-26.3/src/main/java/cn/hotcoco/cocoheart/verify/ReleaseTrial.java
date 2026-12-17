package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.server.level.TicketType;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 两个独立地区，一小时后才触发的任务。只在隔离服观察排队资源。 */
public final class ReleaseTrial extends JavaPlugin implements Listener {
    private static final int BATCHES = 32;
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final List<WeakReference<byte[]>> objects = java.util.Collections.synchronizedList(new ArrayList<>());
    private final List<ScheduledTask> handles = java.util.Collections.synchronizedList(new ArrayList<>());
    private final AtomicInteger started = new AtomicInteger();
    private final AtomicInteger checked = new AtomicInteger();
    private final AtomicInteger held = new AtomicInteger();
    private final AtomicInteger control = new AtomicInteger();
    private final AtomicInteger before = new AtomicInteger();
    private final Set<org.bukkit.entity.ArmorStand> removed = ConcurrentHashMap.newKeySet();
    private final AtomicInteger retired = new AtomicInteger();
    private final List<WeakReference<byte[]>> former = java.util.Collections.synchronizedList(new ArrayList<>());
    private volatile Plugin owner;

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.getWorlds().getFirst().getName()
                .equals("cocoheart_trial_release"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            owner = Bukkit.getPluginManager().getPlugin("ActivationOwner");
            require(owner != null && owner.isEnabled(), "owner");
            getLogger().info("RELEASE_READY");
        }, 5);
    }

    private Runnable payload() {
        byte[] data = new byte[8192];
        objects.add(new WeakReference<>(data));
        return () -> { throw new IllegalStateException("obsolete callback " + data.length); };
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        require(Set.of("CocoWest", "CocoEast").contains(player.getName()), "actor");
        player.setInvulnerable(true);
        int x = player.getName().equals("CocoWest") ? -1536 : 1536;
        player.getScheduler().runDelayed(this, task ->
            player.teleportAsync(new Location(player.getWorld(), x + .5, -60, 8.5)).thenAccept(ok -> {
                require(ok, "move");
                player.getScheduler().runDelayed(this, next -> arrange(player), null, 5);
            }), null, 6);
    }

    private void retireSample(Location loc) {
        var stand = loc.getWorld().spawn(loc, org.bukkit.entity.ArmorStand.class);
        byte[] data = new byte[4096];
        former.add(new WeakReference<>(data));
        removed.add(stand);
        require(stand.getScheduler().execute(this, () -> { throw new IllegalStateException("retired ran"); },
                () -> retired.addAndGet(data.length), 72000), "retirement not queued");
        stand.remove();
    }

    private void arrange(Player player) {
        require(regions.add(TickRegionScheduler.getCurrentRegion().id), "regions");
        var loc = player.getLocation();
        retireSample(loc);
        var place = Bukkit.getRegionScheduler();
        var entity = player.getScheduler();
        for (int i = 0; i < BATCHES; ++i) {
            long delay = 72000L + i;
            var a = payload();
            var b = payload();
            var c = payload();
            var d = payload();
            var e = payload();
            handles.add(place.runDelayed(owner, loc, task -> a.run(), delay));
            handles.add(place.runAtFixedRate(owner, loc, task -> b.run(), delay, 10));
            require(entity.execute(owner, c, c, delay), "entity retired");
            handles.add(entity.runDelayed(owner, task -> d.run(), d, delay));
            handles.add(entity.runAtFixedRate(owner, task -> e.run(), e, delay, 10));
        }
        // 活跃任务与旧任务共用同一个地区。只在最后一个活跃任务完成后才应撤销加载要求。
        place.runDelayed(this, loc, task -> control.incrementAndGet(), 35);
        entity.runDelayed(this, task -> {
            require(hasHold(loc), "missing initial hold");
            before.incrementAndGet();
        }, null, 10);
        entity.runDelayed(this, task -> {
            if (hasHold(loc)) held.incrementAndGet();
            if (checked.incrementAndGet() == 2) {
                Bukkit.getGlobalRegionScheduler().runDelayed(this, later -> finish(), 4);
            }
        }, null, 55);
        if (started.incrementAndGet() == 2) {
            Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                require(handles.size() == BATCHES * 8 && objects.size() == BATCHES * 10, "count");
                require(objects.stream().allMatch(ref -> ref.get() != null), "missing initial payload");
                Bukkit.getPluginManager().disablePlugin(owner);
                require(!owner.isEnabled(), "disable");
                getLogger().info("RELEASE_STOP payloads=" + objects.size() + " handles=" + handles.size());
            });
        }
    }

    private static boolean hasHold(Location loc) {
        var world = ((CraftWorld) loc.getWorld()).getHandle();
        int shift = world.moonrise$getRegionChunkShift();
        int x = ((loc.getBlockX() >> 4) >> shift) << shift;
        int z = ((loc.getBlockZ() >> 4) >> shift) << shift;
        return world.moonrise$getChunkTaskScheduler().chunkHolderManager.getTicketsAt(x, z).stream()
                .anyMatch(ticket -> ticket.getType() == TicketType.REGION_SCHEDULER_API_HOLD);
    }

    private void finish() {
        require(before.get() == 2 && control.get() == 2 && regions.size() == 2, "active tasks");
        long cancelled = handles.stream().filter(t -> t.getExecutionState() == ScheduledTask.ExecutionState.CANCELLED).count();
        // 只在本次临时服请求回收。继续持有任务句柄，检查回调是否已与句柄分离。
        System.gc();
        long alive = objects.stream().filter(ref -> ref.get() != null).count();
        require(removed.size() == 2 && retired.get() == 8192, "retirement callback count");
        getLogger().info("RELEASE_RETIRED callbacks=2 retained=" + former.stream().filter(ref -> ref.get() != null).count());
        getLogger().info("RELEASE_DONE cancelled=" + cancelled + " retained=" + alive + " holds=" + held.get()
                + " controls=" + control.get());
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new IllegalStateException("release " + label);
    }
}
