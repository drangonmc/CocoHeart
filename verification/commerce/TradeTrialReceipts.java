package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.data.ReceiptService;
import cn.hotcoco.cocoheart.trade.TradeBook;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** 交易以游戏账本为准。只有试验服的两个业务插件参与，同一订单只镜像一份回执。 */
public final class TradeTrialReceipts extends TradeTrial {
    private ReceiptService.Book receipts;

    @Override
    public void onEnable() {
        super.onEnable();
        check(Files.isRegularFile(Path.of("isolated-database.trial")), "wrong directory");
        var service = Bukkit.getServicesManager().load(ReceiptService.class);
        check(service != null, "provider unavailable");
        receipts = service.open(ReceiptService.Space.PRIVATE);
    }

    private void waitFor(String marker) throws Exception {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(55);
        while (!Files.exists(Path.of(marker + ".trial"))) {
            if (System.nanoTime() > limit) throw new IllegalStateException("timeout " + marker);
            Thread.sleep(25);
        }
    }

    private AtomicInteger observe(Player p) {
        var ticks = new AtomicInteger();
        p.getScheduler().runAtFixedRate(this, task -> {
            check(Bukkit.isOwnedByCurrentRegion(p), "foreign region");
            ticks.incrementAndGet();
        }, null, 1, 1);
        return ticks;
    }

    @Override
    protected void paymentRecorded(TradeBook.Order order, boolean replay, Player buyer, Player seller) throws Exception {
        check(!Bukkit.isPrimaryThread() && !Bukkit.isGlobalTickThread(), "game thread");
        var id = order.id();
        var value = new ReceiptService.Receipt(order.buyer(), order.price());
        if (!replay) {
            var east = observe(buyer);
            var west = observe(seller);
            getLogger().info("TRADE_WAIT_MYSQL");
            waitFor("mysql-offline");
            int e = east.get();
            int w = west.get();
            try {
                receipts.record(id, value);
                throw new IllegalStateException("database still available");
            } catch (SQLException expected) {
                check(expected.getSQLState() != null && expected.getSQLState().startsWith("08"), "unexpected SQL failure");
            }
            getLogger().info("TRADE_DB_DOWN");
            waitFor("only-mysql");
            check(east.get() > e && west.get() > w, "one region stopped");
            getLogger().info("TRADE_TICKS east=" + (east.get()-e) + " west=" + (west.get()-w));
            check(receipts.record(id, value) == ReceiptService.Result.ADDED, "first receipt");
            getLogger().info("TRADE_SQL_COMMITTED");
            // 提醒服务仍断开。已经核对的交易继续原来的发货流程，重开再对账。
            check(receipts.find(id).orElseThrow().equals(value), "confirmed receipt");
            return;
        }
        // 上层已核对本地成交与买家。中断可能发生在本地扣款和外部登记之间。
        var result = receipts.record(id, value);
        check(result == ReceiptService.Result.REPEATED || result == ReceiptService.Result.ADDED, "replay");
        if (result == ReceiptService.Result.ADDED) getLogger().info("TRADE_REPAIRED single");
        check(receipts.record(id, new ReceiptService.Receipt(order.buyer(), order.price()+1))
                == ReceiptService.Result.CONFLICT, "conflict");
        check(receipts.find(id).orElseThrow().equals(value), "audit value");
        getLogger().info("TRADE_AUDIT_OK replay=" + replay);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
