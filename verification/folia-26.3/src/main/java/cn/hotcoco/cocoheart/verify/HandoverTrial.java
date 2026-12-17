package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 只在本地隔离世界占住现有后台写入槽位，不替换保存方法，不在地区线程上等待。 */
public final class HandoverTrial extends JavaPlugin implements Listener {
    private final boolean reconnect = Files.exists(Path.of("reconnect.trial"));
    private final boolean cut = Files.exists(Path.of("cut.trial"));
    private final boolean restart = Files.exists(Path.of("read.trial"));
    private final CountDownLatch workers = new CountDownLatch(3);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger joins = new AtomicInteger();
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger checked = new AtomicInteger();
    private volatile boolean leaving;
    private volatile boolean timedOut;
    private volatile CompletableFuture<?> firstWrite;
    private volatile long firstRegion;
    private volatile long otherRegion;
    private volatile Player actor;
    private World world;
    private World end;
    private Plugin delay;
    private Plugin ticker;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_handover"), "isolation");
        end = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.THE_END)
                .findFirst().orElseThrow();
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            delay = Bukkit.getPluginManager().getPlugin("ClassicDelay");
            ticker = Bukkit.getPluginManager().getPlugin("PaperTicker");
            require(delay != null && delay.isEnabled() && ticker != null && ticker.isEnabled(), "message plugins");
            getLogger().info("TRANSIT_READY");
        }, 6);
    }

    @Override
    public void onDisable() {
        release.countDown();
    }

    @EventHandler
    public void login(AsyncPlayerPreLoginEvent event) {
        if (event.getName().equals("CocoTrial")) requests.incrementAndGet();
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        boolean main = p.getName().equals("CocoTrial");
        require(main || p.getName().equals("CocoEast"), "actor");
        int visit = main ? joins.incrementAndGet() : 1;
        require(visit <= 2, "extra login");
        p.setInvulnerable(true);
        later(p, 6, () -> {
            if (restart) {
                int expected = cut ? 11 : reconnect ? 43 : 37;
                verify(p, main ? expected : 57, main ? (cut ? 768 : 3072) : -3072);
                if (checked.incrementAndGet() == 2) getLogger().info("TRANSIT_READ main=" + expected + " peer=57");
            } else if (!main) {
                move(p, world, -3072, () -> {
                    mark(p, 57);
                    p.saveData();
                    otherRegion = region();
                    meet();
                    if (reconnect) watch(p);
                });
            } else if (visit == 1) {
                move(p, world, 768, () -> {
                    actor = p;
                    mark(p, 11);
                    p.saveData();
                    require(level(p) == 11, "initial file");
                    meet();
                });
            } else {
                require(reconnect && leaving && release.getCount() == 0 && !timedOut, "joined before final save");
                verify(p, 41, 3072);
                require(level(p) == 41 && firstWrite.isDone(), "wrong final file");
                actor = p;
                mark(p, 43);
                p.saveData();
                p.sendMessage("FRESH-43");
                later(p, 85, () -> finish(p, 43));
            }
        });
    }

    private void meet() {
        if (ready.incrementAndGet() != 2) return;
        try {
            var submit = Class.forName("cn.hotcoco.cocoheart.storage.PlayerWrites").getMethod("submit", Callable.class);
            for (int i = 0; i < 3; i++) {
                submit.invoke(null, (Callable<Boolean>) () -> {
                    workers.countDown();
                    if (!release.await(30, TimeUnit.SECONDS)) timedOut = true;
                    return true;
                });
            }
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
        later(actor, 6, () -> {
            require(workers.getCount() == 0, "writers not held");
            hop(actor, 0);
        });
    }

    private void hop(Player p, int step) {
        int[] positions = {48, 1536, -384, 3072};
        mark(p, 17 + step * 4);
        move(p, step % 2 == 0 ? end : world, positions[step], () -> {
            var job = currentWrite(p);
            if (step == 0) firstWrite = job;
            require(job != null && !job.isDone() && firstWrite == job && level(p) == 11, "old write overtaken");
            if (step < 3) {
                hop(p, step + 1);
                return;
            }
            firstRegion = region();
            require(otherRegion != firstRegion, "regions merged");
            mark(p, 37);
            require(p.performCommand("remind"), "remind");
            later(p, 6, () -> Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                require(pending(delay) == 1 && pending(ticker) == 2, "active counts");
                stop(delay);
                require(pending(ticker) == 2 && !firstWrite.isDone(), "other plugin cancelled");
                getLogger().info("TRANSIT_CROSSED worlds=4 held=true delayed=0 recurring=2");
                if (reconnect) getLogger().info("TRANSIT_LEAVE");
                else {
                    stop(ticker);
                    if (cut) {
                        require(!timedOut && !firstWrite.isDone(), "expected pending save");
                        getLogger().info("TRANSIT_CUT lastConfirmed=11");
                        return;
                    }
                    release.countDown();
                    later(p, 85, () -> finish(p, 37));
                }
            }));
        });
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        if (restart || !reconnect || event.getPlayer() != actor || joins.get() != 1) return;
        require(!firstWrite.isDone() && pending(ticker) == 1, "old session cleanup");
        mark(event.getPlayer(), 41);
        leaving = true;
        getLogger().info("TRANSIT_QUIT pending=true recurring=1");
    }

    private void watch(Player peer) {
        var pulses = new AtomicInteger();
        peer.getScheduler().runAtFixedRate(this, task -> {
            if (!leaving) return;
            verify(peer, 57, -3072);
            require(joins.get() == 1 && !firstWrite.isDone() && region() != firstRegion, "premature join");
            if (pulses.incrementAndGet() < 10 || requests.get() < 2) return;
            task.cancel();
            Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                require(!firstWrite.isDone() && pending(ticker) == 1, "peer lost task");
                stop(ticker);
                getLogger().info("TRANSIT_RELEASE requests=" + requests.get() + " joined=" + joins.get()
                        + " peerTicks=" + pulses.get() + " recurring=0");
                release.countDown();
            });
        }, null, 1, 1);
    }

    private void finish(Player p, int expected) {
        verify(p, expected, 3072);
        require(!timedOut && firstWrite.isDone() && currentWrite(p) == null && level(p) == expected, "last file");
        require(pending(delay) == 0 && pending(ticker) == 0, "revived messages");
        getLogger().info("TRANSIT_DONE level=" + expected + " queued=0");
    }

    private static int pending(Plugin plugin) {
        try {
            return (int) Class.forName("cn.hotcoco.cocoheart.compatibility.MessageTasks")
                    .getMethod("pending", Plugin.class).invoke(null, plugin);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void stop(Plugin plugin) {
        Bukkit.getPluginManager().disablePlugin(plugin);
        require(!plugin.isEnabled() && pending(plugin) == 0
                && HandlerList.getRegisteredListeners(plugin).isEmpty(), "disable");
    }

    private static CompletableFuture<?> currentWrite(Player p) {
        var handle = ((CraftPlayer) p).getHandle();
        try {
            return (CompletableFuture<?>) handle.getClass().getField("cocoheart$autoSave").get(handle);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private void later(Player p, long delay, Runnable action) {
        p.getScheduler().runDelayed(this, task -> {
            require(Bukkit.isOwnedByCurrentRegion(p) && p.isConnected(), "owner");
            action.run();
        }, null, delay);
    }

    private void move(Player p, World target, int x, Runnable next) {
        p.setAllowFlight(true);
        p.setFlying(true);
        var to = new Location(target, x + .5, target == world ? -60 : 120, 8.5);
        p.teleportAsync(to).thenAccept(ok -> {
            require(ok, "teleport");
            later(p, 3, () -> {
                require(p.getWorld() == target && p.getLocation().getBlockX() == x, "arrival");
                next.run();
            });
        });
    }

    private static long region() {
        return TickRegionScheduler.getCurrentRegion().id;
    }

    private static void mark(Player p, int n) {
        p.setLevel(n);
        p.getInventory().setItem(7, new ItemStack(Material.EMERALD, n));
        p.getEnderChest().setItem(9, new ItemStack(Material.DIAMOND, n + 1));
    }

    private void verify(Player p, int n, int x) {
        var bag = p.getInventory();
        var chest = p.getEnderChest();
        require(Bukkit.isOwnedByCurrentRegion(p) && p.getWorld() == world && p.getLocation().getBlockX() == x
                && p.getLocation().getBlockZ() == 8 && p.getLevel() == n, "wrong player state " + p.getName());
        require(new ItemStack(Material.EMERALD, n).equals(bag.getItem(7))
                && new ItemStack(Material.DIAMOND, n + 1).equals(chest.getItem(9))
                && bag.all(Material.EMERALD).size() == 1 && chest.all(Material.DIAMOND).size() == 1
                && bag.all(Material.DIAMOND).isEmpty() && chest.all(Material.EMERALD).isEmpty(), "inventory");
    }

    private static int level(Player p) {
        var dir = MinecraftServer.getServer().getPlayerList().playerIo.getPlayerDir().toPath();
        try {
            return NbtIo.readCompressed(dir.resolve(p.getUniqueId() + ".dat"), NbtAccounter.unlimitedHeap())
                    .getIntOr("XpLevel", -1);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("transit " + reason);
    }
}
