package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.trade.TradeBook;
import cn.hotcoco.cocoheart.trade.TradeBook.Order;
import cn.hotcoco.cocoheart.trade.TradeBook.Result;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.sqlite.JDBC;
import org.sqlite.SQLiteConnection;

/** 只在控制器新建的临时目录验证。异常中断的子进程不会启动 Minecraft。 */
public final class TradeBookCheck {
    private static final UUID BOOK = key(1), BUYER = key(2), SELLER = key(3), OTHER = key(4);
    private static final Order ORDER = new Order(key(5), key(6), BUYER, SELLER, 1250);
    private static final byte[] ITEM = stack();

    private static byte[] stack() {
        try {
            var tag = new net.minecraft.nbt.CompoundTag();
            tag.putString("id", "minecraft:diamond");
            tag.putInt("count", 7);
            tag.putInt("DataVersion", 5023);
            var out = new java.io.ByteArrayOutputStream();
            net.minecraft.nbt.NbtIo.writeCompressed(tag, out);
            return out.toByteArray();
        } catch (java.io.IOException error) {
            throw new IllegalStateException(error);
        }
    }
    private static UUID key(int n) { return new UUID(1, n); }
    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("trade check failed");
    }

    private static TradeBook seed(Path file) throws Exception {
        var book = TradeBook.create(file, BOOK);
        require(book.addAccount(BUYER, 10000) && book.addAccount(SELLER, 10000));
        require(!book.addAccount(BUYER, 99999) && book.balance(BUYER) == 10000);
        require(book.offer(ORDER.offer(), SELLER, 1250, ITEM));
        require(!book.offer(ORDER.offer(), SELLER, 1250, ITEM));
        return book;
    }

    private static void paid(TradeBook book) throws Exception {
        require(book.balance(BUYER) == 8750 && book.balance(SELLER) == 11250);
        require(book.lookup(ORDER).orElseThrow() == Result.PAID);
        require(Arrays.equals(book.itemFor(ORDER.id(), BUYER).orElseThrow(), ITEM));
        require(book.itemFor(ORDER.id(), OTHER).isEmpty());
        var again = book.buy(ORDER);
        require(again.replay() && again.result() == Result.PAID && book.balance(BUYER) == 8750);
    }

    private static void unchanged(TradeBook book) throws Exception {
        require(book.balance(BUYER) == 10000 && book.balance(SELLER) == 10000);
        require(book.lookup(ORDER).isEmpty() && book.itemFor(ORDER.id(), BUYER).isEmpty());
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }
    private static void reject(Action action, Class<? extends Exception> reason) throws Exception {
        try {
            action.run();
        } catch (Exception ex) {
            if (reason.isInstance(ex)) return;
            throw ex;
        }
        throw new IllegalStateException("unexpected success");
    }

    private static void errors(Path folder) throws Exception {
        Path file = folder.resolve("failure.sqlite");
        var book = seed(file);
        reject(() -> TradeBook.create(file, BOOK), java.nio.file.FileAlreadyExistsException.class);
        reject(() -> TradeBook.open(file, OTHER), SQLException.class);
        Path missing = folder.resolve("absent.sqlite");
        reject(() -> TradeBook.open(missing, BOOK), SQLException.class);
        require(Files.notExists(missing));
        reject(() -> book.balance(OTHER), SQLException.class);
        reject(() -> book.offer(ORDER.offer(), SELLER, 500, ITEM), IllegalArgumentException.class);
        reject(() -> new Order(key(9), key(6), BUYER, BUYER, 10), IllegalArgumentException.class);
        reject(() -> new Order(key(9), key(6), BUYER, SELLER, 0), IllegalArgumentException.class);
        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=rw");
             var sql = conn.createStatement()) {
            sql.execute("BEGIN IMMEDIATE");
            reject(() -> book.buy(ORDER), SQLException.class);
            sql.execute("ROLLBACK");
            unchanged(book);
            // 确认拒写发生在两边余额都已变更、收据还不能提交的时刻。
            sql.execute("CREATE TRIGGER fail_receipt BEFORE INSERT ON receipt BEGIN SELECT RAISE(ABORT,'trial failure'); END");
            reject(() -> book.buy(ORDER), SQLException.class);
            sql.execute("DROP TRIGGER fail_receipt");
        }
        unchanged(TradeBook.open(file, BOOK));
        require(book.buy(ORDER).result() == Result.PAID);
        paid(book);
        reject(() -> book.buy(new Order(ORDER.id(), key(6), OTHER, SELLER, 1250)), IllegalArgumentException.class);
        reject(() -> book.buy(new Order(ORDER.id(), key(6), BUYER, SELLER, 123)), IllegalArgumentException.class);
        paid(book);
        require(book.addAccount(OTHER, Long.MAX_VALUE));
        require(book.offer(key(10), OTHER, 1, ITEM));
        require(book.buy(new Order(key(11), key(10), BUYER, OTHER, 1)).result() == Result.SELLER_LIMIT);
        require(book.offer(key(12), SELLER, 9000, ITEM));
        require(book.buy(new Order(key(13), key(12), BUYER, SELLER, 9000)).result() == Result.INSUFFICIENT_FUNDS);
        require(book.buy(new Order(key(14), key(12), BUYER, SELLER, 1)).result() == Result.BAD_OFFER);
        require(book.buy(new Order(key(15), key(12), key(42), SELLER, 9000)).result() == Result.NO_ACCOUNT);
        paid(book);
        reject(() -> book.offer(key(88), SELLER, 250, new byte[]{1, 2, 3}), IllegalArgumentException.class);
        reject(() -> book.offer(key(89), SELLER, 250, new byte[65537]), IllegalArgumentException.class);
        require(book.cancelOffer(key(12), SELLER, key(55)));
        require(!book.cancelOffer(key(12), SELLER, key(55)));
        require(book.buy(new Order(key(56), key(12), OTHER, SELLER, 9000)).result() == Result.SOLD);
        reject(() -> book.cancelOffer(ORDER.offer(), SELLER, key(52)), IllegalStateException.class);
        book.close();
        reject(() -> book.balance(BUYER), SQLException.class);
        System.out.println("TRADE_GUARD invalid oversized cancel closed ok");
        System.out.println("TRADE_ERRORS busy rollback restart conflict insufficient overflow missing wrongBook ok");
    }

    private static void race(Path folder, boolean same) throws Exception {
        var book = seed(folder.resolve(same ? "repeat.sqlite" : "compete.sqlite"));
        book.addAccount(OTHER, 10000);
        var second = same ? ORDER : new Order(key(40), ORDER.offer(), OTHER, SELLER, 1250);
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> { barrier.await(); return book.buy(ORDER); });
            var b = pool.submit(() -> { barrier.await(); return book.buy(second); });
            var first = a.get();
            var last = b.get();
            if (same) {
                require(first.result() == Result.PAID && last.result() == Result.PAID && first.replay() != last.replay());
                paid(book);
            } else {
                boolean won = first.result() == Result.PAID;
                require(won ? last.result() == Result.SOLD : first.result() == Result.SOLD && last.result() == Result.PAID);
                require(book.balance(won ? BUYER : OTHER) == 8750 && book.balance(won ? OTHER : BUYER) == 10000);
                require(book.itemFor(ORDER.id(), BUYER).isPresent() == won);
                require(book.itemFor(second.id(), OTHER).isPresent() != won);
            }
        }
        require(book.balance(SELLER) == 11250);
        System.out.println("TRADE_RACE same=" + same + " charges=1 sold=1");
    }

    // 只在这一个子进程里监听真实 SQLite 更新。没有给交易簿加入中断逻辑。
    private static void stopAfterDebit() throws Exception {
        DriverManager.deregisterDriver(DriverManager.getDriver("jdbc:sqlite:"));
        DriverManager.registerDriver(new JDBC() {
            @Override public Connection connect(String url, Properties settings) throws SQLException {
                SQLiteConnection conn = (SQLiteConnection) super.connect(url, settings);
                if (conn != null) conn.addUpdateListener((op, name, table, row) -> {
                    if (table.equals("account")) Runtime.getRuntime().halt(71);
                });
                return conn;
            }
        });
    }

    public static void main(String[] args) throws Exception {
        Class.forName("org.sqlite.JDBC");
        Path folder = Path.of(args[0]).toRealPath();
        require(folder.getFileName().toString().startsWith("trade-check-") && Files.isRegularFile(folder.resolve("isolated.trial")));
        Path file = folder.resolve("restart.sqlite");
        switch (args[1]) {
            case "prepare" -> {
                seed(file);
                errors(folder);
                race(folder, true);
                race(folder, false);
            }
            case "debit" -> {
                stopAfterDebit();
                TradeBook.open(file, BOOK).buy(ORDER);
                throw new IllegalStateException("no update");
            }
            case "commit" -> {
                var db = TradeBook.open(file, BOOK);
                unchanged(db);
                System.out.println("TRADE_RECOVER buyer=10000 seller=10000 paid=0");
                System.out.flush();
                require(db.buy(ORDER).result() == Result.PAID);
                Runtime.getRuntime().halt(72);
            }
            case "read" -> {
                paid(TradeBook.open(file, BOOK));
                System.out.println("TRADE_FINAL buyer=8750 seller=11250 receipts=1 replay=true");
            }
            default -> throw new IllegalArgumentException();
        }
    }
}
