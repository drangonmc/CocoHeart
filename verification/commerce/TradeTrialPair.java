package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.data.ReceiptService;
import cn.hotcoco.cocoheart.trade.TradeBook;
import cn.hotcoco.cocoheart.trade.TradeIntake;
import cn.hotcoco.cocoheart.trade.TradeMailbox;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** 同一卖家、两位买家和同价的两组钻石。只按订单、买家和物品标记认领。 */
public final class TradeTrialPair extends JavaPlugin implements Listener {
    private static final List<String> NAMES = List.of("CocoWest", "CocoEast", "CocoNorth");
    private static final UUID BOOK = new UUID(4, 1);
    private static final NamespacedKey MARK = new NamespacedKey("trial", "shipment");
    private final Player[] players = new Player[3];
    private final UUID[] ids = new UUID[3];
    private final Set<Long> owners = ConcurrentHashMap.newKeySet();
    private final AtomicInteger ready = new AtomicInteger();
    private final String phase = System.getProperty("trial.phase");
    private static final NamespacedKey CHECK = new NamespacedKey("trial", "other");
    private final boolean reconcile = Files.isRegularFile(Path.of("reconcile.trial"));
    private final boolean seed = "checkpoint".equals(phase);
    private ReceiptService.Book audit;
    private TradeBook book;

    @Override
    public void onEnable() {
        check(Bukkit.getIp().equals("127.0.0.1") && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_trade")
                && Files.isRegularFile(Path.of("pair.trial")) && List.of("checkpoint", "write", "again", "audit").contains(phase));
        audit = Bukkit.getServicesManager().load(ReceiptService.class).open(ReceiptService.Space.PRIVATE);
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY");
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        int site = NAMES.indexOf(p.getName());
        check(site >= 0);
        p.setInvulnerable(true);
        later(p, () -> {
            if (seed) p.teleportAsync(new Location(p.getWorld(), x(site) + .5, -60, 8.5)).thenAccept(ok -> {
                check(ok);
                later(p, () -> prepare(p, site));
            });
            else prepare(p, site);
        });
    }

    private static int x(int site) { return (site + 1) * 1536; }

    private void prepare(Player p, int site) {
        check(p.getLocation().getBlockX() == x(site) && owners.add(TickRegionScheduler.getCurrentRegion().id));
        var block = p.getWorld().getBlockAt(x(site) + 2, -60, 8);
        var mark = List.of(Material.GOLD_BLOCK, Material.LAPIS_BLOCK, Material.IRON_BLOCK).get(site);
        if (seed) {
            block.setType(mark, false);
            p.getInventory().setItem(7, new ItemStack(Material.EMERALD, 10 + site));
            if (reconcile) {
                if (site == 2) p.getInventory().setItem(0, new ItemStack(Material.BREAD, 2));
                p.getPersistentDataContainer().set(CHECK, PersistentDataType.INTEGER, 80 + site);
            }
            if (site == 0) for (int i : List.of(1, 2)) p.getInventory().setItem(3 + i, cargo(i));
            p.saveData();
        }
        check(block.getType() == mark);
        players[site] = p;
        ids[site] = p.getUniqueId();
        if (!seed) verifyBag(site, site == 1 || (site == 2 && phase.equals("again")));
        if (ready.incrementAndGet() == 3) background(() -> {
            Class.forName("org.sqlite.JDBC");
            var file = Path.of("trial.sqlite");
            book = seed ? TradeBook.create(file, BOOK) : TradeBook.open(file, BOOK);
            if (seed) {
                for (UUID id : ids) check(book.addAccount(id, 10000));
                if (reconcile) {
                    // 只把本轮新建并已入账的空账簿留作对照。保留原账本身份和所有人的初始余额。
                    try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:trial.sqlite");
                         var statement = db.createStatement()) {
                        statement.execute("VACUUM INTO 'before-sale.sqlite'");
                        java.nio.file.Files.copy(Path.of("trial.sqlite.checkpoint"), Path.of("before-sale.sqlite.checkpoint"));
                    }
                }
                later(players[0], () -> list(1));
            } else verifyPaid();
        });
    }

    private TradeBook.Order order(int buyer) {
        return new TradeBook.Order(new UUID(4, 10 + buyer), new UUID(4, 20 + buyer), ids[buyer], ids[0], 1250);
    }

    private static ItemStack cargo(int buyer) {
        ItemStack stack = new ItemStack(Material.DIAMOND, 7);
        stack.editMeta(meta -> meta.getPersistentDataContainer().set(MARK, PersistentDataType.INTEGER, buyer));
        return stack;
    }

    private void list(int index) {
        var order = order(index);
        var draft = TradeIntake.begin(book, players[0], index + 3, order.offer(), order.price());
        background(() -> {
            draft.stage();
            later(players[0], () -> {
                var publication = draft.removeAndSave();
                background(() -> {
                    check(publication.publish() && !publication.publish());
                    var result = book.buy(order);
                    check(result.result() == TradeBook.Result.PAID && !result.replay());
                    check(audit.record(order.id(), receipt(index)) == ReceiptService.Result.ADDED);
                    if (index == 1) later(players[0], () -> list(2));
                    else verifyPaid();
                });
            });
        });
    }

    private ReceiptService.Receipt receipt(int buyer) { return new ReceiptService.Receipt(ids[buyer], 1250); }

    private void verifyPaid() throws Exception {
        check(book.balance(ids[0]) == 12500);
        int missing = 0;
        for (int i : List.of(1, 2)) {
            var order = order(i);
            check(book.lookup(order).orElseThrow() == TradeBook.Result.PAID);
            var replay = book.buy(order);
            check(replay.replay() && replay.result() == TradeBook.Result.PAID && book.balance(ids[i]) == 8750);
            check(book.itemFor(order.id(), ids[3-i]).isEmpty());
            var current = audit.find(order.id());
            if (current.isEmpty()) missing++;
            else if (!current.get().equals(receipt(i))) {
                refuse("wrong-buyer");
                return;
            }
        }
        // 拒绝把连错空库当作两笔同时漏写。只允许专门的恢复演练以另一笔已核对记录为依据补一笔。
        if (missing == 2 || (missing > 0 && !(reconcile && phase.equals("write")))) {
            refuse(missing == 2 ? "empty" : "unverified");
            return;
        }
        check(!phase.equals("audit"));
        for (int i : List.of(1, 2)) {
            var order = order(i);
            var result = audit.record(order.id(), receipt(i));
            check(result == ReceiptService.Result.REPEATED || missing == 1 && result == ReceiptService.Result.ADDED);
            if (result == ReceiptService.Result.ADDED) getLogger().info("TRADE_REPAIRED " + i);
            check(audit.record(order.id(), receipt(3-i)) == ReceiptService.Result.CONFLICT);
            check(audit.find(order.id()).orElseThrow().equals(receipt(i)));
        }
        if (reconcile && phase.equals("write")) {
            var older = TradeBook.open(Path.of("before-sale.sqlite"), BOOK);
            later(players[1], () -> {
                var request = TradeMailbox.begin(older, players[1]);
                background(() -> {
                    try (older) {
                        request.fetch();
                        throw new IllegalStateException("accepted old history");
                    } catch (java.sql.SQLException expected) {
                        check("Player receipt is missing from trade history".equals(expected.getMessage()));
                    }
                    getLogger().info("TRADE_STALE rejected");
                    dispatch();
                });
            });
        } else dispatch();
    }

    private void refuse(String reason) {
        getLogger().warning("Trade receipt mismatch, stopped before delivery " + reason);
        if (!phase.equals("audit")) throw new IllegalStateException("inconsistent receipt database");
        getLogger().info("TRADE_DONE audit blocked-" + reason);
    }

    private void dispatch() {
        later(players[0], () -> {
            verifyBag(0, false);
            later(players[1], () -> receive(1));
        });
    }

    private void receive(int buyer) {
        var request = TradeMailbox.begin(book, players[buyer]);
        background(() -> {
            var first = request.fetch();
            var again = request.fetch();
            boolean waiting = buyer == 1 ? seed : !phase.equals("again");
            check(first.isPresent() == waiting && again.isPresent() == waiting);
            if (waiting) check(first.orElseThrow().order().equals(order(buyer).id()));
            later(players[buyer], () -> {
                boolean give = waiting && !(buyer == 2 && seed);
                if (give) {
                    check(first.orElseThrow().deliver() == TradeMailbox.Outcome.INSERTED);
                    check(again.orElseThrow().deliver() == TradeMailbox.Outcome.CHANGED);
                }
                verifyBag(buyer, give || !waiting);
                getLogger().info("TRADE_BOX " + buyer + " " + (give ? "given" : waiting ? "pending" : "already"));
                if (buyer == 1) later(players[2], () -> receive(2));
                else getLogger().info("TRADE_DONE " + phase + " verified");
            });
        });
    }

    private void verifyBag(int site, boolean received) {
        var p = players[site];
        check(Bukkit.isOwnedByCurrentRegion(p));
        var inv = p.getInventory();
        boolean occupied = reconcile && site == 2;
        if (reconcile) check(p.getPersistentDataContainer().getOrDefault(CHECK, PersistentDataType.INTEGER, -1) == 80 + site);
        if (occupied) check(new ItemStack(Material.BREAD, 2).equals(inv.getItem(0)));
        check(inv.all(Material.DIAMOND).size() == (received ? 1 : 0)
                && (!received || cargo(site).equals(inv.getItem(occupied ? 1 : 0)))
                && new ItemStack(Material.EMERALD, 10 + site).equals(inv.getItem(7))
                && p.getEnderChest().all(Material.DIAMOND).isEmpty() && p.getItemOnCursor().getType().isAir());
    }

    private void later(Player player, Runnable action) {
        player.getScheduler().runDelayed(this, task -> {
            check(Bukkit.isOwnedByCurrentRegion(player) && player.isConnected());
            action.run();
        }, null, 6);
    }

    private interface Operation { void run() throws Exception; }

    private void background(Operation action) {
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try { action.run(); }
            catch (Exception failure) { throw new IllegalStateException("pair", failure); }
        });
    }

    private static void check(boolean ok) {
        if (!ok) throw new IllegalStateException("pair mismatch");
    }
}
