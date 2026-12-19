package cn.hotcoco.cocoheart.verify.parcels;

import cn.hotcoco.cocoheart.data.ReceiptService;
import cn.hotcoco.cocoheart.trade.TradeMailbox;
import cn.hotcoco.cocoheart.verify.market.SaleDesk;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** 不接触商店数据库文件。以商店的已付订单、共享回执和玩家收件位置三者为准。 */
public final class ParcelCounter extends JavaPlugin {
    private final String phase = System.getProperty("counter.phase", "");
    private final AtomicInteger attempts = new AtomicInteger();
    private ReceiptService.Book shared;
    private ReceiptService.Book handed;
    private SaleDesk desk;
    private volatile TradeMailbox.Parcel oldParcel;

    private static void check(boolean state, String reason) {
        if (!state) throw new IllegalStateException("parcel " + reason);
    }

    @Override public void onEnable() {
        check("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.hasWhitelist()
                && "cocoheart_trial_counter".equals(Bukkit.getWorlds().getFirst().getName())
                && Files.isRegularFile(Path.of("counter.trial")), "fixture");
        var service = Bukkit.getServicesManager().load(ReceiptService.class);
        shared = service.open(ReceiptService.Space.SHARED);
        handed = service.open(ReceiptService.Space.PRIVATE);
        desk = Bukkit.getServicesManager().load(SaleDesk.class);
        check(desk != null, "desk");
        getLogger().info("COUNTER_READY " + phase);
    }

    private static ItemStack parcel() {
        var item = new ItemStack(Material.DIAMOND, 7);
        item.editMeta(meta -> meta.getPersistentDataContainer().set(
                new NamespacedKey("trial", "parcel"), PersistentDataType.INTEGER, 508));
        return item;
    }

    private static void contents(Player actor, boolean received) {
        check(Bukkit.isOwnedByCurrentRegion(actor) && actor.isConnected()
                && Bukkit.getPlayer(actor.getUniqueId()) == actor, "owner");
        var bag = actor.getInventory();
        for (int i = 0; i < bag.getSize(); i++) {
            ItemStack expected = switch (i) {
                case 0 -> new ItemStack(Material.BREAD, 2);
                case 1 -> received ? parcel() : null;
                case 7 -> new ItemStack(Material.EMERALD, 12);
                default -> null;
            };
            var actual = bag.getItem(i);
            check(expected == null ? actual == null || actual.isEmpty() : expected.equals(actual), "slot " + i);
        }
        check(actor.getEnderChest().isEmpty() && actor.getItemOnCursor().isEmpty(), "cursor");
    }

    private void later(Player actor, Runnable action) {
        check(actor.getScheduler().runDelayed(this, task -> {
            check(Bukkit.isOwnedByCurrentRegion(actor) && actor.isConnected()
                    && Bukkit.getPlayer(actor.getUniqueId()) == actor, "stale response");
            action.run();
        }, null, 4) != null, "schedule");
    }

    @FunctionalInterface private interface Work { void run() throws Exception; }

    private void background(Work work) {
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try {
                check(!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(), "game thread");
                work.run();
            } catch (Exception e) {
                throw new IllegalStateException("parcel check", e);
            }
        });
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        check(sender instanceof Player && args.length == 0 && command.getName().equals("countercollect"), "caller");
        var actor = (Player) sender;
        check(actor.getName().equals("CocoEast"), "recipient");
        var ticket = desk.begin(actor);
        int number = attempts.incrementAndGet();
        boolean delivered = phase.equals("recover") || phase.equals("again");
        contents(actor, delivered);
        if (number == 2) {
            check(phase.equals("claim") && oldParcel != null && oldParcel.deliver() == TradeMailbox.Outcome.OLD_LOGIN,
                    "outdated delivery");
            oldParcel = null;
            contents(actor, false);
            getLogger().info("COUNTER_OLD_REJECTED");
        }
        background(() -> collect(actor, ticket, number));
        return true;
    }

    private void collect(Player actor, SaleDesk.Ticket ticket, int number) throws SQLException {
        check(desk.paid(ticket), "unpaid");
        var expected = new ReceiptService.Receipt(ticket.buyer(), ticket.price());
        var payment = shared.find(ticket.order());
        if (payment.isEmpty() || !payment.get().equals(expected)) {
            check(phase.equals("wrong") || phase.equals("empty"), "ledger divergence");
            check(payment.isEmpty() == phase.equals("empty"), "negative case");
            check(handed.find(ticket.order()).isEmpty(), "receipt before physical delivery");
            desk.finishTrial();
            later(actor, () -> {
                contents(actor, false);
                actor.sendMessage("COUNTER_HOLD");
                getLogger().info("COUNTER_DONE " + phase + " held");
            });
            return;
        }
        check(phase.equals("claim") || phase.equals("recover") || phase.equals("again"), "expected refusal");
        var first = ticket.request().fetch();
        var duplicate = ticket.request().fetch();
        if (phase.equals("claim")) {
            check(handed.find(ticket.order()).isEmpty(), "unexpected private claim");
            var parcel = first.orElseThrow();
            check(parcel.order().equals(ticket.order()) && duplicate.orElseThrow().order().equals(ticket.order()), "wrong order");
            if (number == 1) {
                oldParcel = parcel;
                later(actor, () -> {
                    contents(actor, false);
                    actor.sendMessage("COUNTER_REJOIN");
                    getLogger().info("COUNTER_REJOIN_READY");
                });
                return;
            }
            check(number == 2, "more than one retry");
            later(actor, () -> {
                contents(actor, false);
                var bag = actor.getInventory();
                for (int i = 0; i < 36; i++) {
                    if (i != 0 && i != 7) bag.setItem(i, new ItemStack(Material.COBBLESTONE, 64));
                }
                check(parcel.deliver() == TradeMailbox.Outcome.FULL && !bag.contains(Material.DIAMOND), "full");
                for (int i = 0; i < 36; i++) {
                    if (i != 0 && i != 7) {
                        check(new ItemStack(Material.COBBLESTONE, 64).equals(bag.getItem(i)), "filler");
                        bag.setItem(i, null);
                    }
                }
                check(parcel.deliver() == TradeMailbox.Outcome.INSERTED, "insert");
                check(duplicate.orElseThrow().deliver() == TradeMailbox.Outcome.CHANGED, "second delivery");
                contents(actor, true);
                actor.sendMessage("COUNTER_RECEIVED");
                getLogger().info("COUNTER_DONE claim full-then-inserted");
            });
        } else {
            // 只有在独立试验里逐格核对了标记物和已用领取位置，才允许补记一份私有交付凭据。
            check(first.isEmpty() && duplicate.isEmpty(), "parcel returned again");
            check(handed.find(ticket.order()).isEmpty() == phase.equals("recover"), "claim audit");
            var status = handed.record(ticket.order(), new ReceiptService.Receipt(ticket.buyer(), 7));
            check(status == (phase.equals("recover") ? ReceiptService.Result.ADDED : ReceiptService.Result.REPEATED),
                    "claim result");
            check(shared.find(ticket.order()).orElseThrow().equals(expected), "payment changed");
            check(handed.record(ticket.order(), expected) == ReceiptService.Result.CONFLICT, "amount overlap");
            desk.finishTrial();
            later(actor, () -> {
                contents(actor, true);
                actor.sendMessage("COUNTER_ALREADY");
                getLogger().info("COUNTER_DONE " + phase + " " + status);
            });
        }
    }
}
