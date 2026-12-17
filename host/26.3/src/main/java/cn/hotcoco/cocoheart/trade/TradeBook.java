package cn.hotcoco.cocoheart.trade;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * 插件自有的本地交易簿。只处理同一库里的余额和已经托管的货物。
 * 数额使用最小单位。调用者在后台使用，负责身份、权限、入库和出库。
 * 写入异常时必须沿用原订单编号核对或重试，不能另起一单。
 */
public final class TradeBook {
    public record Order(UUID id, UUID offer, UUID buyer, UUID seller, long price) {
        public Order {
            Objects.requireNonNull(id);
            Objects.requireNonNull(offer);
            Objects.requireNonNull(buyer);
            Objects.requireNonNull(seller);
            if (buyer.equals(seller) || price <= 0) throw new IllegalArgumentException("Invalid trade terms");
        }
    }

    public enum Result { PAID, SOLD, BAD_OFFER, NO_ACCOUNT, INSUFFICIENT_FUNDS, SELLER_LIMIT }
    public record Receipt(Result result, boolean replay) {}

    private final Path path;
    private final UUID bookId;

    private TradeBook(Path path, UUID bookId) {
        this.path = path.toAbsolutePath().normalize();
        this.bookId = Objects.requireNonNull(bookId);
    }

    /** 只在服主明确创建时调用。不会覆盖已有文件，失败也不会自动重建。 */
    public static TradeBook create(Path path, UUID bookId) throws IOException, SQLException {
        var book = new TradeBook(path, bookId);
        checkThread();
        Files.createFile(book.path);
        book.write(true, db -> {
            try (var sql = db.createStatement()) {
                sql.executeUpdate("CREATE TABLE book (version INTEGER NOT NULL, id TEXT PRIMARY KEY) STRICT");
                sql.executeUpdate("CREATE TABLE account (id TEXT PRIMARY KEY, balance INTEGER NOT NULL CHECK(balance >= 0)) STRICT");
                sql.executeUpdate("""
                        CREATE TABLE offer (
                            id TEXT PRIMARY KEY, seller TEXT NOT NULL REFERENCES account(id),
                            price INTEGER NOT NULL CHECK(price > 0), item BLOB NOT NULL CHECK(length(item) > 0)
                        ) STRICT
                        """);
                sql.executeUpdate("""
                        CREATE TABLE receipt (
                            sequence INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE,
                            offer TEXT NOT NULL, buyer TEXT NOT NULL,
                            seller TEXT NOT NULL, price INTEGER NOT NULL, result TEXT NOT NULL
                        ) STRICT
                        """);
                sql.executeUpdate("CREATE INDEX buyer_inbox ON receipt(buyer,sequence) WHERE result='PAID'");
                sql.executeUpdate("CREATE UNIQUE INDEX sold_once ON receipt(offer) WHERE result='PAID'");
            }
            change(db, "INSERT INTO book VALUES (1,?)", bookId);
            return null;
        });
        return book;
    }

    public static TradeBook open(Path path, UUID bookId) throws SQLException {
        var book = new TradeBook(path, bookId);
        try (var db = book.connect()) {
            book.verify(db);
        }
        return book;
    }

    /** 已有账户不会重新领取初始余额。 */
    public boolean addAccount(UUID player, long initial) throws SQLException {
        if (initial < 0) throw new IllegalArgumentException("Negative initial balance");
        return write(false, db -> change(db, "INSERT INTO account VALUES (?,?) ON CONFLICT(id) DO NOTHING",
                player, initial) == 1);
    }

    /** 货物必须已经由调用者托管。同一份货物必须复用同一个编号。 */
    public boolean offer(UUID id, UUID seller, long price, byte[] item) throws SQLException {
        if (price <= 0 || item.length == 0) throw new IllegalArgumentException("Invalid offer");
        byte[] copy = item.clone();
        return write(false, db -> {
            if (change(db, "INSERT INTO offer VALUES (?,?,?,?) ON CONFLICT(id) DO NOTHING",
                    id, seller, price, copy) == 1) return true;
            try (var query = statement(db, "SELECT item FROM offer WHERE id=? AND seller=? AND price=?", id, seller, price);
                 var rows = query.executeQuery()) {
                if (!rows.next() || !Arrays.equals(copy, rows.getBytes(1))) throw new IllegalArgumentException("Offer conflict");
            }
            return false;
        });
    }

    public long balance(UUID player) throws SQLException {
        try (var db = connect()) {
            verify(db);
            Long amount = balance(db, player);
            if (amount == null) throw new SQLException("Missing account");
            return amount;
        }
    }

    /** 只读核对，不创建账户或订单。数据库错误不能当成查无此单。 */
    public Optional<Result> lookup(Order order) throws SQLException {
        try (var db = connect()) {
            verify(db);
            return Optional.ofNullable(recorded(db, order));
        }
    }

    public Receipt buy(Order order) throws SQLException {
        return write(false, db -> {
            Result previous = recorded(db, order);
            if (previous != null) return new Receipt(previous, true);
            Result result = transfer(db, order);
            changeOne(db, "INSERT INTO receipt(id,offer,buyer,seller,price,result) VALUES (?,?,?,?,?,?)", order.id, order.offer, order.buyer,
                    order.seller, order.price, result.name());
            return new Receipt(result, false);
        });
    }

    /** 只读取已付订单所对应的货物。重复读取不能作为再次发放的依据。 */
    public Optional<byte[]> itemFor(UUID orderId, UUID buyer) throws SQLException {
        try (var db = connect()) {
            verify(db);
            try (var query = statement(db, """
                    SELECT o.item FROM offer o JOIN receipt r ON o.id=r.offer AND o.seller=r.seller AND o.price=r.price
                    WHERE r.id=? AND r.buyer=? AND r.result='PAID'
                    """, orderId, buyer); var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(rows.getBytes(1)) : Optional.empty();
            }
        }
    }

    UUID id() { return bookId; }

    record Delivery(UUID order, byte[] data) {}

    // 游标使用订单编号。若数据库被换成较早的备份，不能悄悄从第一单重发。
    Optional<Delivery> next(UUID buyer, UUID previous) throws SQLException {
        try (var db = connect()) {
            verify(db);
            long after = 0;
            if (previous != null) {
                try (var query = statement(db, "SELECT sequence FROM receipt WHERE id=? AND buyer=? AND result='PAID'",
                        previous, buyer); var rows = query.executeQuery()) {
                    if (!rows.next()) throw new SQLException("Player receipt is missing from trade history");
                    after = rows.getLong(1);
                }
            }
            try (var query = statement(db, """
                    SELECT r.id,o.item FROM receipt r JOIN offer o ON o.id=r.offer AND o.seller=r.seller AND o.price=r.price
                    WHERE r.buyer=? AND r.result='PAID' AND r.sequence>? ORDER BY r.sequence LIMIT 1
                    """, buyer, after); var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(new Delivery(UUID.fromString(rows.getString(1)), rows.getBytes(2)))
                        : Optional.empty();
            }
        }
    }

    private static Result transfer(Connection db, Order order) throws SQLException {
        try (var query = statement(db, """
                SELECT EXISTS(SELECT 1 FROM receipt WHERE offer=? AND result='PAID')
                FROM offer WHERE id=? AND seller=? AND price=?
                """, order.offer, order.offer, order.seller, order.price); var rows = query.executeQuery()) {
            if (!rows.next()) return Result.BAD_OFFER;
            if (rows.getBoolean(1)) return Result.SOLD;
        }
        Long buyer = balance(db, order.buyer);
        Long seller = balance(db, order.seller);
        if (buyer == null || seller == null) return Result.NO_ACCOUNT;
        if (buyer < order.price) return Result.INSUFFICIENT_FUNDS;
        if (seller > Long.MAX_VALUE - order.price) return Result.SELLER_LIMIT;
        changeOne(db, "UPDATE account SET balance=? WHERE id=?", buyer - order.price, order.buyer);
        changeOne(db, "UPDATE account SET balance=? WHERE id=?", seller + order.price, order.seller);
        return Result.PAID;
    }

    private static Long balance(Connection db, UUID player) throws SQLException {
        try (var query = statement(db, "SELECT balance FROM account WHERE id=?", player); var rows = query.executeQuery()) {
            return rows.next() ? rows.getLong(1) : null;
        }
    }

    private static Result recorded(Connection db, Order order) throws SQLException {
        try (var query = statement(db, "SELECT offer,buyer,seller,price,result FROM receipt WHERE id=?", order.id);
             var rows = query.executeQuery()) {
            if (!rows.next()) return null;
            if (!order.offer.toString().equals(rows.getString(1)) || !order.buyer.toString().equals(rows.getString(2))
                    || !order.seller.toString().equals(rows.getString(3)) || order.price != rows.getLong(4)) {
                throw new IllegalArgumentException("Order id already used with different terms");
            }
            return Result.valueOf(rows.getString(5));
        }
    }

    private static void checkThread() {
        if (TickThread.isTickThread()) throw new IllegalStateException("Run TradeBook outside the game tick");
    }

    private Connection connect() throws SQLException {
        checkThread();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new SQLException("Trade file missing");
        var db = DriverManager.getConnection("jdbc:sqlite:" + path.toUri().toASCIIString() + "?mode=rw");
        try (var statement = db.createStatement()) {
            statement.execute("PRAGMA busy_timeout=750");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA synchronous=FULL");
            return db;
        } catch (SQLException failure) {
            try { db.close(); } catch (SQLException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    private void verify(Connection db) throws SQLException {
        try (var sql = db.createStatement(); var rows = sql.executeQuery("SELECT version,id FROM book")) {
            if (!rows.next() || rows.getInt(1) != 1 || !bookId.toString().equals(rows.getString(2)) || rows.next()) {
                throw new SQLException("Wrong trade file or version");
            }
        }
    }

    @FunctionalInterface
    private interface Write<T> { T run(Connection db) throws SQLException; }

    private <T> T write(boolean creating, Write<T> action) throws SQLException {
        try (var db = connect(); var sql = db.createStatement()) {
            // 取得写入权之后才核对订单和余额，避免两个地区都看到同一件未售的货物。
            sql.execute("BEGIN IMMEDIATE");
            try {
                if (!creating) verify(db);
                T result = action.run(db);
                sql.execute("COMMIT");
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                try { sql.execute("ROLLBACK"); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        }
    }

    private static PreparedStatement statement(Connection db, String sql, Object... parameters) throws SQLException {
        var query = db.prepareStatement(sql);
        for (int i = 0; i < parameters.length; i++) {
            Object value = Objects.requireNonNull(parameters[i]);
            if (value instanceof byte[] bytes) query.setBytes(i + 1, bytes);
            else if (value instanceof Long amount) query.setLong(i + 1, amount);
            else query.setString(i + 1, value.toString());
        }
        return query;
    }

    private static int change(Connection db, String sql, Object... parameters) throws SQLException {
        try (var query = statement(db, sql, parameters)) {
            return query.executeUpdate();
        }
    }

    private static void changeOne(Connection db, String sql, Object... parameters) throws SQLException {
        if (change(db, sql, parameters) != 1) throw new SQLException("Unexpected trade update count");
    }
}
