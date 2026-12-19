package cn.hotcoco.cocoheart.verify.market;

import cn.hotcoco.cocoheart.data.ReceiptService;
import cn.hotcoco.cocoheart.trade.TradeBook;
import cn.hotcoco.cocoheart.trade.TradeIntake;
import cn.hotcoco.cocoheart.trade.TradeMailbox;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** 试验商店只负责寄存、发布、成交和确认回执。另一个插件完成领取。 */
public final class MarketCounter extends JavaPlugin implements Listener, SaleDesk {
    private static final UUID BOOK = new UUID(32, 1);
    private static final UUID OFFER = new UUID(32, 2);
    private static final UUID ORDER = new UUID(32, 3);
    private final AtomicInteger ready = new AtomicInteger();
    private final String phase = System.getProperty("counter.phase", "");
    private volatile Player west, east;
    private volatile long westOwner, eastOwner;
    private volatile TradeBook ledger;
    private volatile TradeBook.Order order;
    private ReceiptService.Book sales;
    private ReceiptService.Book shared;

    private static void check(boolean state, String what) {
        if (!state) throw new IllegalStateException("counter " + what);
    }

    @Override public void onEnable() {
        check("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.hasWhitelist()
                && "cocoheart_trial_counter".equals(Bukkit.getWorlds().getFirst().getName())
                && Files.isRegularFile(Path.of("counter.trial")), "fixture");
        var receipts = Bukkit.getServicesManager().load(ReceiptService.class);
        sales = receipts.open(ReceiptService.Space.PRIVATE);
        shared = receipts.open(ReceiptService.Space.SHARED);
        Bukkit.getServicesManager().register(SaleDesk.class, this, this, ServicePriority.Normal);
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override public void onDisable() {
        Bukkit.getServicesManager().unregisterAll(this);
        var current = ledger;
        ledger = null;
        if (current != null) Thread.startVirtualThread(current::close);
    }

    @Override public void finishTrial() {
        check(!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(), "close thread");
        var current = ledger;
        ledger = null;
        current.close();
        getLogger().info("COUNTER_LEDGER_CLOSED");
    }

    private static ItemStack stack() {
        var item = new ItemStack(Material.DIAMOND, 7);
        item.editMeta(meta -> meta.getPersistentDataContainer().set(
                new NamespacedKey("trial", "parcel"), PersistentDataType.INTEGER, 508));
        return item;
    }

    private void later(Player player, Runnable action) {
        check(player.getScheduler().runDelayed(this, ignored -> {
            check(Bukkit.isOwnedByCurrentRegion(player) && player.isConnected()
                    && Bukkit.getPlayer(player.getUniqueId()) == player, "old player");
            action.run();
        }, null, 5) != null, "schedule");
    }

    @FunctionalInterface private interface Work { void start() throws Exception; }

    private void background(Work job) {
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try {
                check(!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(), "game thread");
                job.start();
            } catch (Exception failure) {
                throw new IllegalStateException("counter failed", failure);
            }
        });
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var actor = event.getPlayer();
        boolean seller = actor.getName().equals("CocoWest");
        check(seller || actor.getName().equals("CocoEast"), "actor");
        actor.setInvulnerable(true);
        int x = seller ? 1536 : 8192;
        later(actor, () -> {
            if (phase.equals("sell")) {
                actor.teleportAsync(new Location(actor.getWorld(), x + .5, -60, 8.5)).thenAccept(ok -> {
                    check(ok, "move");
                    later(actor, () -> arrive(actor, seller, x));
                });
            } else arrive(actor, seller, x);
        });
    }

    private void arrive(Player actor, boolean seller, int x) {
        check(actor.getLocation().getBlockX() == x, "position");
        var bag = actor.getInventory();
        if (phase.equals("sell")) {
            check(bag.isEmpty(), "new player");
            bag.setItem(7, new ItemStack(Material.EMERALD, seller ? 11 : 12));
            if (seller) bag.setItem(4, stack());
            else bag.setItem(0, new ItemStack(Material.BREAD, 2));
            actor.saveData();
        }
        check(new ItemStack(Material.EMERALD, seller ? 11 : 12).equals(bag.getItem(7)), "marker");
        if (seller) {
            west = actor;
            westOwner = TickRegionScheduler.getCurrentRegion().id;
            if (!phase.equals("sell")) check(!bag.contains(Material.DIAMOND), "sold goods returned");
        } else {
            east = actor;
            eastOwner = TickRegionScheduler.getCurrentRegion().id;
            check(new ItemStack(Material.BREAD, 2).equals(bag.getItem(0)), "occupied slot");
        }
        int arrivals = ready.incrementAndGet();
        if (arrivals == 3) {
            check(!seller && phase.equals("claim") && eastOwner != westOwner, "rejoin");
            later(actor, () -> check(actor.performCommand("countercollect"), "rejoin collect"));
            return;
        }
        if (arrivals != 2) return;
        check(westOwner != eastOwner, "not independent");
        order = new TradeBook.Order(ORDER, OFFER, east.getUniqueId(), west.getUniqueId(), 1250);
        getLogger().info("COUNTER_REGIONS independent=true");
        background(() -> {
            Class.forName("org.sqlite.JDBC");
            Path file = Path.of("trial.sqlite");
            if (phase.equals("sell")) {
                ledger = TradeBook.create(file, BOOK);
                check(ledger.addAccount(order.seller(), 10000) && ledger.addAccount(order.buyer(), 10000), "accounts");
                later(west, () -> check(west.performCommand("counterlist"), "list"));
            } else {
                ledger = TradeBook.open(file, BOOK);
                verifyPaid();
                later(east, () -> check(east.performCommand("countercollect"), "pickup"));
            }
        });
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        check(phase.equals("sell") && sender instanceof Player && args.length == 0, "command");
        if (command.getName().equals("counterlist")) {
            check(sender == west && Bukkit.isOwnedByCurrentRegion(west), "seller");
            var parcel = TradeIntake.begin(ledger, west, 4, OFFER, 1250);
            background(() -> {
                parcel.stage();
                later(west, () -> {
                    var publication = parcel.removeAndSave();
                    check(!west.getInventory().contains(Material.DIAMOND), "removal");
                    background(() -> {
                        check(publication.publish() && !publication.publish(), "publish once");
                        later(west, () -> {
                            west.sendMessage("COUNTER_LISTED");
                            later(east, () -> check(east.performCommand("counterbuy"), "buy"));
                        });
                    });
                });
            });
        } else {
            check(command.getName().equals("counterbuy") && sender == east && Bukkit.isOwnedByCurrentRegion(east), "buyer");
            background(() -> {
                var paid = ledger.buy(order);
                check(paid.result() == TradeBook.Result.PAID && !paid.replay(), "pay once");
                var amount = new ReceiptService.Receipt(order.buyer(), order.price());
                var intake = new ReceiptService.Receipt(order.seller(), order.price());
                check(sales.record(ORDER, intake) == ReceiptService.Result.ADDED, "seller receipt");
                check(shared.record(ORDER, amount) == ReceiptService.Result.ADDED, "payment receipt");
                check(shared.record(ORDER, amount) == ReceiptService.Result.REPEATED, "payment replay");
                verifyPaid();
                finishTrial();
                later(east, () -> {
                    east.sendMessage("COUNTER_PAID");
                    getLogger().info("COUNTER_DONE sell pending");
                });
            });
        }
        return true;
    }

    private void verifyPaid() throws SQLException {
        check(ledger.lookup(order).orElseThrow() == TradeBook.Result.PAID && ledger.buy(order).replay(), "replay");
        check(ledger.balance(order.seller()) == 11250 && ledger.balance(order.buyer()) == 8750, "balances");
        check(ledger.itemFor(ORDER, order.seller()).isEmpty(), "wrong recipient");
        check(sales.find(ORDER).orElseThrow().equals(new ReceiptService.Receipt(order.seller(), 1250)), "private");
    }

    @Override public Ticket begin(Player actor) {
        var current = order;
        check(Bukkit.isOwnedByCurrentRegion(actor) && actor == east && actor.isConnected()
                && actor.getUniqueId().equals(current.buyer()), "pickup actor");
        return new Ticket(ORDER, actor.getUniqueId(), current.price(), TradeMailbox.begin(ledger, actor));
    }

    @Override public boolean paid(Ticket ticket) throws SQLException {
        var current = order;
        return isEnabled() && current.id().equals(ticket.order()) && current.buyer().equals(ticket.buyer())
                && current.price() == ticket.price() && ledger.lookup(current).orElseThrow() == TradeBook.Result.PAID;
    }
}
