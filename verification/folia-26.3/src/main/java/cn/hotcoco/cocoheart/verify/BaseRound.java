package cn.hotcoco.cocoheart.verify;

import static cn.hotcoco.cocoheart.verify.BaseMachines.check;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 一批人的地区任务。退场后移除玩家引用，下一批重新建立四地的检查计数。 */
final class BaseRound {
    private final JavaPlugin plugin;
    private final Map<Integer, Visitor> visitors = new ConcurrentHashMap<>();
    private final AtomicInteger arrived = new AtomicInteger();
    private final AtomicInteger completed = new AtomicInteger();
    private final AtomicInteger left = new AtomicInteger();
    private final BaseMachines machines;
    private final String phase;
    private final int count;
    private volatile boolean mayLeave;

    static World isolatedWorld() {
        var world = Bukkit.getWorlds().getFirst();
        check(Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist() && !Bukkit.getOnlineMode()
                && world.getName().equals("cocoheart_trial_longrun")
                && System.getProperty("cocoheart.recording", "").matches("[0-9a-f]{32}")
                && Bukkit.getPluginManager().isPluginEnabled("CocoHeartRecorder"), "isolated recorder required");
        return world;
    }

    BaseRound(JavaPlugin plugin, String phase, int count, boolean mayLeave) {
        this.plugin = plugin;
        this.phase = phase;
        this.count = count;
        this.mayLeave = mayLeave;
        check(List.of("build", "store", "refill", "verify").contains(phase)
                && List.of(4, 8, 50, 100, 200).contains(count), "stage or count");
        machines = new BaseMachines(plugin, ((CraftWorld) isolatedWorld()).getHandle(), phase, phase + "/");
    }

    boolean empty() {
        return left.get() == count && visitors.isEmpty();
    }

    void release() {
        check(!mayLeave && machines.done() && completed.get() == count && visitors.size() == count
                && left.get() == 0 && Bukkit.getOnlinePlayers().size() == count, "incomplete round");
        mayLeave = true;
    }

    private boolean deposit() {
        return phase.equals("build") || phase.equals("store");
    }

    private int id(Player player) {
        String name = player.getName();
        check(name.matches("CocoMill[0-9]{3}"), "test actor");
        int id = Integer.parseInt(name.substring(8));
        check(id < count, "test roster");
        return id;
    }

    void join(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        int id = id(player);
        check(left.get() == 0, "join during departure");
        var visitor = new Visitor(id, player);
        check(visitors.putIfAbsent(id, visitor) == null, "duplicate login");
        player.setInvulnerable(true);
        player.setAllowFlight(true);
        player.setFlying(true);
        player.getScheduler().runDelayed(plugin, task -> visitor.start(), null, 5);
    }

    void click(InventoryClickEvent event) {
        Player player = (Player) event.getWhoClicked();
        visitors.get(id(player)).clicked(event);
    }

    void quit(PlayerQuitEvent event) {
        Visitor user = visitors.get(id(event.getPlayer()));
        if (!mayLeave || !machines.done() || completed.get() != count || user == null
                || event.getPlayer() != user.player || !user.done) {
            plugin.getLogger().severe("DRILL_EARLY_LEAVE " + user.id);
            return;
        }
        check(visitors.remove(user.id, user), "missing visitor");
        if (left.incrementAndGet() == count) plugin.getLogger().info("DRILL_LEFT " + count);
    }

    // 每名角色的可变状态均由该角色的地区读取和修改，不持有其他角色的背包。
    private final class Visitor {
        final int id;
        final Player player;
        final Location point;
        final ItemStack token;
        final ItemStack goods;
        int age;
        int active;
        int window = -1;
        int state;
        boolean done;
        boolean clicked;
        long opened;
        long received;

        Visitor(int id, Player player) {
            this.id = id;
            this.player = player;
            int rank = id / 4;
            this.point = new Location(player.getWorld(), (id % 4 + 1) * 1536 + 23.5 + (rank % 10 - 4) * 1.5,
                    94, 1551.5 + (rank / 10 - 2) * 1.5);
            this.token = new ItemStack(Material.EMERALD, 1 + id / 50);
            this.goods = new ItemStack(Material.DIAMOND, 1 + id % 50);
        }

        boolean here() {
            return Bukkit.isOwnedByCurrentRegion(player) && player.isConnected()
                    && player.getLocation().distanceSquared(point) < 1
                    && token.equals(player.getInventory().getItem(8));
        }

        void start() {
            if (phase.equals("build")) {
                check(player.getInventory().isEmpty() && player.getEnderChest().isEmpty(), "first inventory");
                player.getInventory().setItem(8, token.clone());
                player.getInventory().setItem(2, goods.clone());
                player.teleportAsync(point).thenAccept(ok -> {
                    if (ok) enter();
                    else plugin.getLogger().severe("DRILL_TRANSFER_FAILED " + id);
                });
            } else enter();
        }

        void enter() {
            player.getScheduler().runAtFixedRate(plugin, task -> {
                check(++age <= 6000 && here() && left.get() == 0, "missing player " + id);
                if (age == 1) {
                    inventory(phase.equals("refill"), phase.equals("build") ? 2 : 7);
                    if (arrived.incrementAndGet() == count) {
                        check(Bukkit.getOnlinePlayers().size() == count, "online");
                        plugin.getLogger().info("DRILL_ARRIVED " + count);
                    }
                }
                if (arrived.get() != count) return;
                if (id < 4 && state == 0) {
                    state = 1;
                    machines.start(player, id, this::here);
                }
                if (machines.done()) check(done, "machine window missed " + id);
                if (!machines.running()) return;
                if (phase.equals("verify")) {
                    task.cancel();
                    inventory(false, 7);
                    finish();
                } else if (++active == 12 + id % 140) {
                    task.cancel();
                    open();
                }
            }, null, 12, 1);
        }

        void inventory(boolean deposited, int slot) {
            check(here() && player.getItemOnCursor().isEmpty(), "cursor or location " + id);
            inspect(player.getInventory(), deposited ? -1 : slot, true);
            inspect(player.getEnderChest(), deposited ? 0 : -1, false);
        }

        void inspect(Inventory inventory, int slot, boolean personal) {
            ItemStack[] contents = inventory.getContents();
            check(slot < contents.length, "slot");
            for (int i = 0; i < contents.length; i++) {
                ItemStack actual = contents[i];
                ItemStack expected = personal && i == 8 ? token : i == slot ? goods : null;
                check(expected == null ? actual == null || actual.isEmpty() : expected.equals(actual),
                        "unexpected item " + id + " personal=" + personal + " slot=" + i);
            }
        }

        void open() {
            var view = player.openInventory(player.getEnderChest());
            check(view != null && view.getTopInventory().getSize() == 27, "open");
            player.getScheduler().runDelayed(plugin, task -> {
                var menu = ((CraftPlayer) player).getHandle().containerMenu;
                check(here() && machines.running() && menu.containerId > 0, "menu");
                window = menu.containerId;
                opened = machines.elapsed();
                plugin.getLogger().info("DRILL_MENU " + id + " " + window + " " + menu.getStateId());
            }, null, 2);
        }

        void clicked(InventoryClickEvent event) {
            int slot = phase.equals("build") ? 56 : phase.equals("store") ? 61 : 0;
            check(here() && !clicked && !phase.equals("verify") && !event.isCancelled() && event.isShiftClick()
                    && event.getWhoClicked() == player && event.getRawSlot() == slot && machines.running()
                    && window > 0 && ((CraftPlayer) player).getHandle().containerMenu.containerId == window
                    && goods.equals(event.getCurrentItem()), "click " + id);
            clicked = true;
            received = machines.elapsed();
            player.getScheduler().runDelayed(plugin, task -> {
                inventory(deposit(), 7);
                player.closeInventory();
                finish();
            }, null, 2);
        }

        void finish() {
            check(machines.running() && !done && left.get() == 0 && (clicked != phase.equals("verify")), "finish");
            done = true;
            plugin.getLogger().info("DRILL_OK " + id + " " + opened + " " + received + " " + machines.elapsed());
            if (completed.incrementAndGet() == count) {
                check(Bukkit.getOnlinePlayers().size() == count, "absent");
                plugin.getLogger().info("DRILL_ALL " + count);
            }
        }
    }
}
