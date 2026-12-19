package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 依次在玩家地区和异步调度器请求传送。只在角色当前地区核对位置和背包。 */
public final class TeleportTrial extends JavaPlugin implements Listener {
    private static final List<String> CASES = List.of("cancel-local", "cancel-far", "cancel-world", "cancel-async",
            "replace", "edit", "allow-local", "allow-far", "allow-world", "invalid-world", "invalid-number",
            "recursive", "allow-async", "finish");
    private final AtomicInteger completed = new AtomicInteger();
    private final boolean previous = Boolean.getBoolean("trial.previous");
    private final boolean read = Boolean.getBoolean("trial.read");
    private volatile Request current;
    private World home;
    private World nether;
    private Player player;

    private static final class Request {
        final String kind;
        final Location from;
        final Location to;
        final Location changed;
        final long origin;
        final AtomicInteger events = new AtomicInteger();
        final TeleportCause cause;
        volatile boolean nestedRejected;

        Request(String kind, Location from, Location to, Location changed) {
            this.kind = kind;
            this.from = from;
            this.to = to;
            this.changed = changed;
            this.origin = TickRegionScheduler.getCurrentRegion().id;
            this.cause = kind.endsWith("async") ? TeleportCause.COMMAND : TeleportCause.PLUGIN;
        }
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("teleport " + reason);
    }

    @Override public void onEnable() {
        home = Bukkit.getWorlds().getFirst();
        check(Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist()
                && home.getName().equals("cocoheart_trial_event"), "fixture");
        nether = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.NETHER).findFirst().orElseThrow();
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("EVENT_READY");
    }

    private void inventory() {
        for (int i = 0; i < player.getInventory().getSize(); i++) {
            var stack = player.getInventory().getItem(i);
            check(i == 17 ? new ItemStack(Material.EMERALD, 13).equals(stack) : stack == null || stack.isEmpty(), "slot " + i);
        }
        check(player.getItemOnCursor().isEmpty(), "cursor");
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        check(player == null && event.getPlayer().getName().equals("CocoWest"), "actor");
        player = event.getPlayer();
        player.setInvulnerable(true);
        player.setAllowFlight(true);
        player.setFlying(true);
        player.getScheduler().runDelayed(this, task -> {
            if (read) {
                inventory();
                check(at(player.getLocation(), location(home, 1536)), "restart");
                getLogger().info("EVENT_DONE read slot17=13");
                return;
            }
            check(player.getInventory().isEmpty(), "empty");
            player.getInventory().setItem(17, new ItemStack(Material.EMERALD, 13));
            player.teleportAsync(location(home, 1536)).thenAccept(ok -> {
                check(ok, "setup");
                player.getScheduler().runDelayed(this, first -> next(0), null, 12);
            });
        }, null, 8);
    }

    private Location location(World world, int x) {
        return new Location(world, x + .5, world == home ? -60 : 132, 8.5, 37f, 12f);
    }

    private static boolean at(Location value, Location target) {
        return value.getWorld() == target.getWorld() && Math.abs(value.getX() - target.getX()) < .001
                && Math.abs(value.getZ() - target.getZ()) < .001 && Math.abs(value.getY() - target.getY()) < .001;
    }

    private void next(int index) {
        check(Bukkit.isOwnedByCurrentRegion(player) && player.isConnected(), "source ownership");
        inventory();
        if (index == CASES.size()) {
            check(completed.get() == index, "completions");
            player.saveData();
            getLogger().info("EVENT_DONE live count=" + index + " slot17=13");
            return;
        }
        String kind = CASES.get(index);
        Location from = player.getLocation();
        Location to = switch (kind) {
            case "cancel-local", "allow-local" -> from.clone().add(2, 0, 0);
            case "cancel-world", "allow-world" -> location(from.getWorld() == nether ? home : nether, 11024);
            case "replace" -> location(home, 6144);
            case "edit" -> location(home, 10240);
            case "finish" -> location(home, 1536);
            default -> location(home, from.getBlockX() < 5000 ? 8192 : 2048);
        };
        var request = new Request(kind, from, to, location(kind.equals("replace") ? nether : home, 4096));
        current = request;
        Runnable attempt = () -> {
            Location param = request.to.clone();
            CompletableFuture<Boolean> response = request.cause == TeleportCause.PLUGIN
                    ? player.teleportAsync(param) : player.teleportAsync(param, request.cause);
            param.setX(777);
            response.whenComplete((ok, error) -> {
                if (error != null) {
                    getLogger().severe("EVENT_FAILED " + kind + " " + error.getClass().getSimpleName());
                    return;
                }
                check(completed.incrementAndGet() == index + 1, "duplicate result");
                player.getScheduler().runDelayed(this, done -> {
                    check(Bukkit.isOwnedByCurrentRegion(player) && player.isConnected(), "arrival ownership");
                    boolean refuse = kind.startsWith("cancel") || kind.startsWith("invalid") || kind.equals("recursive");
                    boolean change = kind.equals("replace") || kind.equals("edit");
                    Location expected = previous ? to : refuse ? from : change ? request.changed : to;
                    boolean landed = at(player.getLocation(), expected);
                    long owner = TickRegionScheduler.getCurrentRegion().id;
                    getLogger().info("EVENT_RESULT " + kind + " events=" + request.events.get() + " accepted=" + ok
                            + " atExpected=" + landed + " sameOwner=" + (owner == request.origin)
                            + " nestedRejected=" + request.nestedRejected);
                    check(request.events.get() == (previous ? 0 : 1), "event count " + kind);
                    check(ok == (previous || !refuse) && landed, "target " + kind);
                    if (!previous && kind.equals("recursive")) check(request.nestedRejected, "re-entry");
                    if (kind.equals("allow-far")) check(owner != request.origin, "independent regions");
                    inventory();
                    current = null;
                    next(index + 1);
                }, null, 7);
            });
        };
        if (kind.endsWith("async")) Bukkit.getAsyncScheduler().runNow(this, task -> attempt.run());
        else attempt.run();
    }

    @EventHandler public void guard(PlayerTeleportEvent event) {
        var request = current;
        if (request == null) return;
        check(event.getPlayer() == player && Bukkit.isOwnedByCurrentRegion(player)
                && TickRegionScheduler.getCurrentRegion().id == request.origin, "callback owner");
        check(request.events.incrementAndGet() == 1, "double dispatch");
        check(event.getCause() == request.cause && at(event.getFrom(), request.from) && at(event.getTo(), request.to),
                "request " + request.kind);
        if (request.kind.startsWith("cancel")) {
            event.setCancelled(true);
        } else if (request.kind.equals("replace")) {
            event.setTo(request.changed);
        } else if (request.kind.equals("edit")) {
            event.getTo().setX(request.changed.getX());
        } else if (request.kind.equals("invalid-number")) {
            event.getTo().setX(Double.NaN);
        } else if (request.kind.equals("invalid-world")) {
            event.getTo().setWorld(null);
        } else if (request.kind.equals("recursive")) {
            event.setCancelled(true);
            var nested = player.teleportAsync(request.changed);
            request.nestedRejected = nested.isDone() && Boolean.FALSE.equals(nested.getNow(null));
        }
    }
}
