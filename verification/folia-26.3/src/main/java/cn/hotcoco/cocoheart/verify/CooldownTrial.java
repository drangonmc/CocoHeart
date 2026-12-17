package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 仅供独立白名单世界。真实命令由玩家在自己的地区发出。读表时两次命令都已返回。 */
public final class CooldownTrial extends JavaPlugin implements Listener {
    private final int rounds = Integer.getInteger("trial.rounds", 12);
    private final boolean stagger = Boolean.getBoolean("trial.stagger");
    private final Map<String, Player> actors = new ConcurrentHashMap<>();
    private final Map<String, Long> regions = new ConcurrentHashMap<>();
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger arrived = new AtomicInteger();
    private final AtomicInteger finished = new AtomicInteger();
    private final CyclicBarrier start = new CyclicBarrier(2);
    private PluginCommand command;
    private CommandExecutor original;
    private Location spawn;
    private volatile int round;

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_cooldown")
                && rounds >= 1 && rounds <= 60, "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            command = Bukkit.getPluginCommand("spawn");
            require(command != null && command.getPlugin().getName().equals("TPspawn")
                    && command.getPlugin().isEnabled() && command.getPlugin().getConfig().getDouble("cooldown") == 60, "plugin");
            original = command.getExecutor();
            require(original.getClass().getName().equals("me.honeyberries.tpSpawn.SpawnCommand"), "command");
            spawn = world.getSpawnLocation();
            getLogger().info("COOLDOWN_READY " + entries().getClass().getName());
        }, 8);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        var name = player.getName();
        require((name.equals("CocoWest") || name.equals("CocoEast")) && actors.putIfAbsent(name, player) == null, "actor");
        later(player, 5, () -> {
            player.setInvulnerable(true);
            player.getInventory().setItem(6, cargo(player));
            away(player, () -> {
                var permission = player.addAttachment(this, "tpspawn.command.spawn", false);
                player.performCommand("spawn");
                later(player, 10, () -> {
                    require(atBase(player), "denied");
                    permission.remove();
                    require(player.hasPermission("tpspawn.command.spawn") && !player.hasPermission("tpspawn.cooldown.bypass"), "permissions");
                    if (ready.incrementAndGet() == 2) global(this::nextRound);
                });
            });
        });
    }

    private void nextRound() {
        if (round == rounds) {
            if (Boolean.getBoolean("trial.edges")) checkExceptions();
            else finish();
            return;
        }
        // 第一轮保留注册时的实例。后续通过原类的公开构造器重建，仅重现命令首次使用。
        if (round++ != 0) {
            try {
                command.setExecutor(original.getClass().getConstructor().newInstance());
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        }
        require(entries().isEmpty(), "new command");
        arrived.set(0);
        finished.set(0);
        regions.clear();
        for (var player : actors.values()) {
            later(player, stagger && !west(player) ? 9 : 1, () -> {
                require(atBase(player), "base");
                regions.put(player.getName(), TickRegionScheduler.getCurrentRegion().id);
                if (!stagger) align();
                issue(player);
                awaitArrival(player, 120, () -> {
                    if (arrived.incrementAndGet() == 2) global(this::inspect);
                });
            });
        }
    }

    private void checkExceptions() {
        // 保留最后一轮的命令和两人的成功记录。一人仅获免冷却许可，另一人等满真实的 60 秒。
        require(entries().size() == 2, "missing before exceptions");
        finished.set(0);
        for (var p : actors.values()) {
            later(p, west(p) ? 1 : 1220, () -> {
                require(atBase(p) && !p.hasPermission("tpspawn.cooldown.bypass"), "initial permission");
                long age = System.currentTimeMillis() - ((Double) entries().get(p.getUniqueId())).longValue();
                require((age < 60000) == west(p), "clock");
                var skip = west(p) ? p.addAttachment(this, "tpspawn.cooldown.bypass", true) : null;
                issue(p);
                awaitArrival(p, 120, () -> {
                    if (skip != null) skip.remove();
                    require(cargo(p).equals(p.getInventory().getItem(6)), "exception inventory");
                    getLogger().info("COOLDOWN_EDGE " + p.getName() + " age=" + age + " bypass=" + west(p));
                    if (finished.incrementAndGet() == 2) global(this::finish);
                });
            });
        }
    }

    private void finish() {
        command.setExecutor(original);
        getLogger().info("COOLDOWN_DONE rounds=" + rounds);
    }

    private void inspect() {
        require(regions.size() == 2 && regions.values().stream().distinct().count() == 2, "two regions");
        var table = entries();
        for (var p : actors.values()) {
            var stamp = table.get(p.getUniqueId());
            boolean present = stamp != null;
            if (present) require(stamp instanceof Double ms && Math.abs(System.currentTimeMillis() - ms) < 30000, "stale");
            later(p, 1, () -> away(p, () -> {
                require(!p.hasPermission("tpspawn.cooldown.bypass"), "unexpected bypass");
                issue(p);
                later(p, 24, () -> {
                    require(atBase(p) || atSpawn(p), "unknown position");
                    boolean repeated = atSpawn(p);
                    require(cargo(p).equals(p.getInventory().getItem(6)), "inventory");
                    getLogger().info("COOLDOWN_CHECK " + round + " " + p.getName() + " entry=" + present + " returned=" + repeated);
                    if (repeated) away(p, this::complete);
                    else complete();
                });
            }));
        }
    }

    private void complete() {
        if (finished.incrementAndGet() == 2) global(this::nextRound);
    }

    private Map<?, ?> entries() {
        try {
            var executor = command.getExecutor();
            var field = executor.getClass().getDeclaredField("cooldowns");
            field.setAccessible(true);
            return (Map<?, ?>) field.get(executor);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private void issue(Player p) {
        require(p.hasPermission("tpspawn.command.spawn") && p.performCommand("spawn"), "spawn command");
    }

    private void align() {
        // 只有这份试验在请求前对齐两地时间，限时退出。服务器核心和原插件没有等待点。
        try {
            start.await(1, TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new IllegalStateException("regions did not meet", failure);
        }
    }

    private void global(Runnable next) {
        Bukkit.getGlobalRegionScheduler().run(this, task -> next.run());
    }

    private void later(Player actor, long ticks, Runnable next) {
        actor.getScheduler().runDelayed(this, task -> {
            require(Bukkit.isOwnedByCurrentRegion(actor), "ownership");
            next.run();
        }, null, ticks);
    }

    private void awaitArrival(Player actor, int remaining, Runnable next) {
        later(actor, 2, () -> {
            require(remaining > 0, "teleport timeout");
            if (atSpawn(actor)) next.run();
            else awaitArrival(actor, remaining - 1, next);
        });
    }

    private void away(Player actor, Runnable next) {
        var base = new Location(spawn.getWorld(), (west(actor) ? -1536 : 1536) + .5, -60, 1544.5);
        actor.teleportAsync(base).thenAccept(ok -> {
            require(ok, "return to base");
            later(actor, 5, () -> {
                require(atBase(actor), "base arrival");
                next.run();
            });
        });
    }

    private boolean atSpawn(Player p) {
        return p.getWorld() == spawn.getWorld() && p.getLocation().distanceSquared(spawn) <= 4;
    }

    private boolean atBase(Player p) {
        var pos = p.getLocation();
        return pos.getWorld() == spawn.getWorld() && pos.getBlockX() == (west(p) ? -1536 : 1536)
                && pos.getBlockZ() == 1544;
    }

    private boolean west(Player p) {
        return p.getName().equals("CocoWest");
    }

    private ItemStack cargo(Player p) {
        return west(p) ? new ItemStack(Material.EMERALD, 9) : new ItemStack(Material.DIAMOND, 7);
    }

    private static void require(boolean check, String label) {
        if (!check) throw new IllegalStateException("cooldown " + label);
    }
}
