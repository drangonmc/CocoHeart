package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 同一角色先下线再重登，跨两个实际地区及世界。停用时有长延时和重复任务待执行。 */
public final class ClockTrial extends JavaPlugin implements Listener {
    private World world;
    private Plugin delay;
    private Plugin ticker;
    private final AtomicInteger logins = new AtomicInteger();
    private volatile boolean ended;
    private long origin;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_clock"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            var manager = Bukkit.getPluginManager();
            for (String name : Set.of("NoAudience", "ClockGift", "TaskHandle")) {
                require(manager.getPlugin(name) == null, "unexpected consumer " + name);
            }
            delay = manager.getPlugin("ClassicDelay");
            ticker = manager.getPlugin("PaperTicker");
            require((delay == null) == (ticker == null), "partial start");
            getLogger().info("CLOCK_READY active=" + (delay != null));
        }, 5);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        require(p.getName().equals("CocoTrial"), "actor");
        int login = logins.incrementAndGet();
        if (delay == null) return;
        p.setAllowFlight(true);
        p.setLevel(login == 1 ? 10 : 1);
        later(p, 9, () -> {
            if (login == 1) {
                require(p.performCommand("remind"), "first command");
                later(p, 8, () -> {
                    require(pending(delay) == 1 && pending(ticker) == 1, "before quit");
                    getLogger().info("CLOCK_LEAVE pending=2");
                });
            } else {
                require(login == 2, "extra login");
                travel(p, world, -1533, () -> {
                    origin = TickRegionScheduler.getCurrentRegion().id;
                    require(p.performCommand("remind"), "second command");
                    later(p, 12, () -> travel(p, world, 1538, () -> {
                        require(TickRegionScheduler.getCurrentRegion().id != origin, "same region");
                        p.setLevel(2);
                        later(p, 15, () -> {
                            World end = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.THE_END)
                                    .findFirst().orElseThrow();
                            travel(p, end, 48, () -> {
                                p.setLevel(3);
                                later(p, 80, () -> finish(p));
                            });
                        });
                    }));
                });
            }
        });
    }

    private void later(Player p, int delayTicks, Runnable job) {
        p.getScheduler().runDelayed(this, tick -> {
            require(p.isOnline() && Bukkit.isOwnedByCurrentRegion(p), "actor moved");
            job.run();
        }, null, delayTicks);
    }

    private void travel(Player p, World target, int x, Runnable next) {
        p.teleportAsync(new Location(target, x + .5, target == world ? -60 : 92, 8.5)).thenAccept(ok -> {
            require(ok, "teleport");
            later(p, 2, () -> {
                require(p.getWorld() == target && p.getLocation().getBlockX() == x, "destination");
                p.setAllowFlight(true);
                if (target != world) p.setFlying(true);
                next.run();
            });
        });
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        if (ended || logins.get() != 1 || delay == null) return;
        int registered = pending(delay) + pending(ticker);
        int queued = queued(event.getPlayer());
        getLogger().info("CLOCK_QUIT pending=" + registered + " queued=" + queued);
        require(registered == 0 && queued == 0, "retained at quit");
        released(event.getPlayer());
        var id = event.getPlayer().getUniqueId();
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, tick -> {
            require(pending(delay) == 0 && pending(ticker) == 0, "offline references");
            if (Bukkit.getPlayer(id) != null) return;
            tick.cancel();
            getLogger().info("CLOCK_GONE pending=0");
        }, 6, 1);
    }

    private void finish(Player p) {
        require(pending(delay) == 0 && pending(ticker) == 1, "late delivery count");
        p.setLevel(4);
        require(p.performCommand("remind"), "before stop");
        later(p, 6, () -> {
            require(queued(p) == 2, "two queued at stop");
            require(!HandlerList.getRegisteredListeners(ticker).isEmpty(), "missing listener before stop");
            Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                require(pending(delay) == 1 && pending(ticker) == 1, "missing jobs at stop");
                for (Plugin plugin : new Plugin[]{delay, ticker}) {
                    Bukkit.getPluginManager().disablePlugin(plugin);
                    require(!plugin.isEnabled() && pending(plugin) == 0, "stop cleanup");
                    require(HandlerList.getRegisteredListeners(plugin).isEmpty()
                            && Bukkit.getServicesManager().getRegistrations(plugin).isEmpty(), "registration cleanup");
                }
                later(p, 3, () -> {
                    require(queued(p) == 0, "queue retained callbacks");
                    released(p);
                    p.sendMessage("STOP-MARK");
                    later(p, 85, () -> {
                        require(pending(delay) + pending(ticker) == 0, "jobs returned");
                        ended = true;
                        getLogger().info("CLOCK_DONE teleports=3 login=2 quitPending=0 disablePending=0 listeners=0 queuedBefore=2 queuedAfter=0 wait=85");
                    });
                });
            });
        });
    }

    /** 试验在玩家所属地区直接核实底层等候队列，不能只看核心的登记数。 */
    private int queued(Player p) {
        try {
            var scheduler = ((org.bukkit.craftbukkit.entity.CraftPlayer) p).taskScheduler;
            var batches = scheduler.getClass().getDeclaredField("oneTimeDelayed");
            var state = scheduler.getClass().getDeclaredField("stateLock");
            var due = scheduler.getClass().getDeclaredField("currentlyExecuting");
            due.setAccessible(true);
            batches.setAccessible(true);
            state.setAccessible(true);
            int count = 0;
            synchronized (state.get(scheduler)) {
                var all = new java.util.ArrayList<Object>(((java.util.Map<?, ?>) batches.get(scheduler)).values());
                all.add(due.get(scheduler));
                for (Object batch : all) {
                    for (Object task : (Iterable<?>) batch) {
                        var run = task.getClass().getDeclaredMethod("run");
                        run.setAccessible(true);
                        if (run.invoke(task).getClass().getName().equals(
                                "cn.hotcoco.cocoheart.compatibility.MessageTasks$Job")) count++;
                    }
                }
            }
            return count;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void released(Player user) {
        try {
            var bridge = Class.forName("cn.hotcoco.cocoheart.compatibility.MessageTasks");
            var owners = bridge.getDeclaredField("ACTIVE");
            var sessions = bridge.getDeclaredField("SESSIONS");
            owners.setAccessible(true);
            sessions.setAccessible(true);
            var active = (java.util.Map<?, ?>) owners.get(null);
            synchronized (active) {
                require(!active.containsKey(delay) && !active.containsKey(ticker)
                        && !((java.util.Map<?, ?>) sessions.get(null)).containsKey(user), "owner or session retained");
            }
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private int pending(Plugin plugin) {
        try {
            var bridge = Class.forName("cn.hotcoco.cocoheart.compatibility.MessageTasks");
            return (int) bridge.getMethod("pending", Plugin.class).invoke(null, plugin);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void require(boolean ok, String what) {
        if (!ok) throw new IllegalStateException("clock trial " + what);
    }
}
