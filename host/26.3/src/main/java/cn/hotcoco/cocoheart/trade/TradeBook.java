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
public final class TradeBook implements AutoCloseable {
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
    private volatile String identity;
    private volatile boolean paired;
    private volatile boolean closed;
    private final java.util.concurrent.locks.ReentrantReadWriteLock lifetime = new java.util.concurrent.locks.ReentrantReadWriteLock();

    /** 仅后台调用。拒绝新写入，等待本对象已接受的写入结束。 */
    @Override public void close() {
        checkThread();
        closed = true;
        lifetime.writeLock().lock();
        lifetime.writeLock().unlock();
    }

    private TradeBook(Path path, UUID bookId) {
        this.path = path.toAbsolutePath().normalize();
        this.bookId = Objects.requireNonNull(bookId);
    }

    /** 只在服主明确创建时调用。不会覆盖已有文件，失败也不会自动重建。 */
    public static TradeBook create(Path path, UUID bookId) throws IOException, SQLException {
        checkThread();
        Objects.requireNonNull(bookId);
        Path target = path.toAbsolutePath().normalize();
        if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) throw new java.nio.file.FileAlreadyExistsException(target.toString());
        if (!Files.notExists(LedgerCheckpoint.file(target), LinkOption.NOFOLLOW_LINKS)) {
            throw new java.nio.file.FileAlreadyExistsException("Trade checkpoint exists for " + target);
        }
        Path temporary = Files.createTempFile(target.getParent(), ".creating-trade-", ".sqlite");
        try {
            new TradeBook(temporary, bookId).initialize();
            Files.move(temporary, target);
            cn.hotcoco.cocoheart.storage.SaveFile.confirmDirectory(target.getParent());
        } finally {
            Files.deleteIfExists(temporary);
        }
        return open(target, bookId);
    }

    private void initialize() throws SQLException {
        write(true, db -> {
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
            upgrade(db);
            return null;
        });
    }

    public static TradeBook open(Path path, UUID bookId) throws SQLException {
        var book = new TradeBook(path, bookId);
        try (var db = book.connect()) {
            book.verify(db);
            LedgerCheckpoint.checkMode(db, "main");
            if (exists(db, "SELECT 1 FROM sqlite_master WHERE type='table' AND name='ledger_id'")) {
                book.identity = readIdentity(db);
            }
        }
        if (book.identity == null) {
            if (!Files.notExists(LedgerCheckpoint.file(book.path), LinkOption.NOFOLLOW_LINKS)) {
                throw new SQLException("Unexpected checkpoint for an older trade file");
            }
            book.write(false, db -> { book.upgrade(db); return null; });
        }
        try (var db = book.connect()) {
            book.verify(db);
            LedgerCheckpoint.activate(db, book.path);
            book.paired = true;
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
        if (price <= 0 || item == null || item.length == 0 || item.length > MAX_ITEM) throw new IllegalArgumentException("Invalid offer");
        byte[] copy = item.clone();
        checkThread();
        validate(copy);
        return write(false, db -> {
            if (exists(db, "SELECT 1 FROM intake WHERE id=?", id)) throw new IllegalStateException("Pending physical deposit");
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

    String instance() { return identity; }

    private void upgrade(Connection db) throws SQLException {
        try (var sql = db.createStatement()) {
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS ledger_id (slot INTEGER PRIMARY KEY CHECK(slot=1), id TEXT NOT NULL) STRICT");
            sql.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS intake (
                        id TEXT PRIMARY KEY, seller TEXT NOT NULL REFERENCES account(id),
                        price INTEGER NOT NULL CHECK(price > 0), item BLOB NOT NULL CHECK(length(item) > 0)
                    ) STRICT
                    """);
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS held (id TEXT PRIMARY KEY REFERENCES receipt(id)) STRICT");
            sql.executeUpdate("CREATE TABLE IF NOT EXISTS held_reason (id TEXT PRIMARY KEY REFERENCES held(id), reason TEXT NOT NULL) STRICT");
        }
        change(db, "INSERT INTO ledger_id VALUES(1,?) ON CONFLICT DO NOTHING", UUID.randomUUID());
        identity = readIdentity(db);
    }

    private static String readIdentity(Connection db) throws SQLException {
        try (var sql = db.createStatement(); var rows = sql.executeQuery("SELECT id FROM ledger_id WHERE slot=1")) {
            if (!rows.next()) throw new SQLException("Missing ledger identity");
            return UUID.fromString(rows.getString(1)).toString();
        }
    }

    // 旧版可能留下多张草稿。无法凭编号或数据库行的顺序判断哪一件确实已扣，保留现场等核对。
    private static UUID pendingDeposit(Connection db, UUID seller) throws SQLException {
        try (var query = statement(db, "SELECT id FROM intake WHERE seller=? LIMIT 2", seller);
             var rows = query.executeQuery()) {
            if (!rows.next()) return null;
            UUID pending = UUID.fromString(rows.getString(1));
            if (rows.next()) throw new IllegalStateException("Multiple pending deposits, review before publishing");
            return pending;
        }
    }

    void stage(UUID id, UUID seller, long price, byte[] item, UUID previous) throws SQLException {
        checkThread();
        if (price <= 0) throw new IllegalArgumentException("Invalid deposit price");
        validate(item);
        write(false, db -> {
            // 先判断有没有尚未结清的入库，再比对已发布的历史，避免把正常待续操作报成回档。
            UUID pending = pendingDeposit(db, seller);
            if (pending != null && (!pending.equals(id) || pending.equals(previous))) {
                throw new IllegalStateException("Complete the previous deposit first");
            }
            // 只跟踪真正从玩家背包扣除并发布的寄存。外部托管的报价不代表玩家已交货。
            try (var query = statement(db, "SELECT offer FROM last_deposit WHERE seller=?", seller);
                 var rows = query.executeQuery()) {
                if (rows.next() && (previous == null || !previous.toString().equals(rows.getString(1)))) {
                    throw new IllegalStateException("Previous deposit differs from latest physical listing");
                }
            }
            if (previous != null) {
                if (exists(db, "SELECT 1 FROM intake WHERE id=?", previous)) {
                    throw new IllegalStateException("Complete the previous deposit first");
                }
                // 玩家档还记得上一次寄存，交易簿必须保留同一卖家的对应报价。
                if (!exists(db, "SELECT 1 FROM offer WHERE id=? AND seller=?", previous, seller)) {
                    throw new IllegalStateException("Previous deposit missing or belongs to a different seller");
                }
            }
            if (exists(db, "SELECT 1 FROM offer WHERE id=?", id)) throw new IllegalStateException("Already listed");
            int created = change(db, "INSERT INTO intake VALUES (?,?,?,?) ON CONFLICT DO NOTHING", id, seller, price, item);
            if (created == 0 && !exists(db, "SELECT 1 FROM intake WHERE id=? AND seller=? AND price=? AND item=?", id, seller, price, item)) {
                throw new IllegalArgumentException("Staged listing conflict");
            }
            return null;
        });
    }

    boolean publish(UUID seller, UUID id) throws SQLException {
        return write(false, db -> {
            if (exists(db, "SELECT 1 FROM offer WHERE id=? AND seller=?", id, seller)) return false;
            if (!id.equals(pendingDeposit(db, seller))) throw new IllegalStateException("No matching pending deposit");
            changeOne(db, "INSERT INTO offer SELECT * FROM intake WHERE id=? AND seller=?", id, seller);
            changeOne(db, "DELETE FROM intake WHERE id=? AND seller=?", id, seller);
            changeOne(db, """
                    INSERT INTO last_deposit(seller,offer) VALUES(?,?)
                    ON CONFLICT(seller) DO UPDATE SET offer=excluded.offer
                    """, seller, id);
            return true;
        });
    }

    /** 未售商品撤回后走原卖家的同一领取流程，绝不由调用者再手工发一份。 */
    public boolean cancelOffer(UUID offer, UUID seller, UUID returnId) throws SQLException {
        return write(false, db -> {
            if (exists(db, "SELECT 1 FROM receipt WHERE id=? AND offer=? AND buyer=? AND result='RETURNED'", returnId, offer, seller)) return false;
            if (exists(db, "SELECT 1 FROM receipt WHERE offer=? AND result IN ('PAID','RETURNED')", offer)) {
                throw new IllegalStateException("Offer already settled");
            }
            changeOne(db, """
                    INSERT INTO receipt(id,offer,buyer,seller,price,result)
                    SELECT ?,id,seller,seller,price,'RETURNED' FROM offer WHERE id=? AND seller=?
                    """, returnId, offer, seller);
            return true;
        });
    }

    private static boolean exists(Connection db, String text, Object... params) throws SQLException {
        try (var sql = statement(db, text, params); var rows = sql.executeQuery()) { return rows.next(); }
    }

    /** 保存原始订单及货物，只隔离无法投递的旧记录。只有收件流程确认为无效后才能调用。 */
    void hold(UUID order, UUID player) throws SQLException {
        hold(order, player, "INVALID_ITEM");
    }

    private void hold(UUID order, UUID player, String reason) throws SQLException {
        write(false, db -> {
            change(db, "INSERT OR IGNORE INTO held SELECT id FROM receipt WHERE id=? AND buyer=? AND result IN ('PAID','RETURNED')", order, player);
            change(db, "INSERT OR IGNORE INTO held_reason SELECT id,? FROM held JOIN receipt USING(id) WHERE id=? AND buyer=?", reason, order, player);
            return null;
        });
    }

    public Optional<String> heldReason(UUID player, UUID order) throws SQLException {
        try (var db = connect()) {
            verify(db);
            try (var q = statement(db, "SELECT reason FROM held_reason JOIN receipt USING(id) WHERE id=? AND buyer=?", order, player);
                 var rows = q.executeQuery()) {
                return rows.next() ? Optional.of(rows.getString(1)) : Optional.empty();
            }
        }
    }

    public java.util.List<UUID> held(UUID player) throws SQLException {
        try (var db = connect()) {
            verify(db);
            try (var q = statement(db, "SELECT id FROM receipt JOIN held USING(id) WHERE buyer=? ORDER BY sequence", player);
                 var rows = q.executeQuery()) {
                var ids = new java.util.ArrayList<UUID>();
                while (rows.next()) ids.add(UUID.fromString(rows.getString(1)));
                return java.util.List.copyOf(ids);
            }
        }
    }

    private static final int MAX_ITEM = 65536;

    static void validate(byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_ITEM) throw new IllegalArgumentException("Invalid item length");
        try (var gzip = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(bytes))) {
            byte[] plain = gzip.readNBytes(524289);
            if (plain.length > 524288) throw new IllegalArgumentException("Item expands beyond limit");
            var input = new java.io.DataInputStream(new java.io.ByteArrayInputStream(plain));
            var tag = net.minecraft.nbt.NbtIo.read(input, net.minecraft.nbt.NbtAccounter.create(1048576L));
            var id = tag.getStringOr("id", "");
            int count = tag.getIntOr("count", 0);
            if (input.available() != 0 || tag.getIntOr("DataVersion", 0) <= 0 || !id.startsWith("minecraft:")
                    || id.equals("minecraft:air") || count < 1 || count > 99) throw new IllegalArgumentException("Invalid escrowed item");
            int max = tag.getCompound("components").map(c -> c.getIntOr("minecraft:max_stack_size", 0)).orElse(0);
            if (org.bukkit.Bukkit.getServer() != null) {
                var type = org.bukkit.Material.matchMaterial(id);
                if (type == null || !type.isItem() || type.isAir()) throw new IllegalArgumentException("Unknown item");
                if (max == 0) max = type.getMaxStackSize();
            }
            if (max == 0) max = 64;
            if (max < 1 || max > 99 || count > max) throw new IllegalArgumentException("Too many items");
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException("Cannot validate escrowed item", failure);
        }
    }

    UUID id() { return bookId; }

    record Delivery(UUID order, byte[] data) {}

    // 游标使用订单编号。若数据库被换成较早的备份，不能悄悄从第一单重发。
    Optional<Delivery> next(UUID buyer, UUID previous) throws SQLException {
        for (int attempt = 0; attempt < 32; attempt++) {
            var result = readNext(buyer, previous);
            if (result.isEmpty()) return result;
            var delivery = result.orElseThrow();
            if (delivery.data() == null) {
                hold(delivery.order(), buyer, "OFFER_MISMATCH");
                System.getLogger(TradeBook.class.getName()).log(System.Logger.Level.WARNING,
                        "CocoHeart: missing or inconsistent offer held for review " + delivery.order());
                continue;
            }
            try {
                validate(delivery.data());
                return result;
            } catch (IllegalArgumentException invalid) {
                hold(delivery.order(), buyer);
                System.getLogger(TradeBook.class.getName()).log(System.Logger.Level.WARNING,
                        "CocoHeart: invalid stored item held for review " + delivery.order());
            }
        }
        throw new SQLException("Too many invalid deliveries, check held orders");
    }

    private Optional<Delivery> readNext(UUID buyer, UUID previous) throws SQLException {
        try (var db = connect()) {
            db.setAutoCommit(false);
            verify(db);
            long after = 0;
            if (previous != null) {
                try (var query = statement(db, "SELECT sequence FROM receipt WHERE id=? AND buyer=? AND result IN ('PAID','RETURNED')",
                        previous, buyer); var rows = query.executeQuery()) {
                    if (!rows.next()) throw new SQLException("Player receipt is missing from trade history");
                    after = rows.getLong(1);
                }
            }
            try (var query = statement(db, """
                    SELECT r.id,CASE WHEN o.id IS NULL THEN NULL WHEN length(o.item) <= 65536 THEN o.item ELSE X'' END
                    FROM receipt r LEFT JOIN offer o ON o.id=r.offer AND o.seller=r.seller AND o.price=r.price
                    WHERE r.buyer=? AND r.result IN ('PAID','RETURNED') AND r.sequence>?
                    AND NOT EXISTS (SELECT 1 FROM held WHERE id=r.id) ORDER BY r.sequence LIMIT 1
                    """, buyer, after); var rows = query.executeQuery()) {
                return rows.next() ? Optional.of(new Delivery(UUID.fromString(rows.getString(1)), rows.getBytes(2)))
                        : Optional.empty();
            }
        }
    }

    private static Result transfer(Connection db, Order order) throws SQLException {
        try (var query = statement(db, """
                SELECT EXISTS(SELECT 1 FROM receipt WHERE offer=? AND result IN ('PAID','RETURNED'))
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
        if (closed) throw new SQLException("Trade book closed");
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new SQLException("Trade file missing");
        String url = "jdbc:sqlite:" + path.toUri().toASCIIString() + "?mode=rw";
        java.sql.Driver driver = loadDriver(url);
        var db = driver.connect(url, new java.util.Properties());
        if (db == null) throw new SQLException("Cannot open trade file");
        return configure(db);
    }

    private static java.sql.Driver loadDriver(String url) throws SQLException {
        try {
            Class<?> expected = Class.forName("org.sqlite.JDBC", true, TradeBook.class.getClassLoader());
            var driver = DriverManager.getDriver(url);
            if (!expected.isInstance(driver)) throw new SQLException("Unexpected trade driver");
            return driver;
        } catch (ClassNotFoundException missing) {
            throw new SQLException("SQLite driver unavailable", missing);
        }
    }

    private Connection configure(Connection db) throws SQLException {
        try (var statement = db.createStatement()) {
            statement.execute("PRAGMA busy_timeout=750");
            statement.execute("PRAGMA foreign_keys=ON");
            statement.execute("PRAGMA synchronous=FULL");
            if (paired) LedgerCheckpoint.attach(db, LedgerCheckpoint.file(path));
            return db;
        } catch (SQLException | RuntimeException | Error failure) {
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
        if (identity != null && !identity.equals(readIdentity(db))) throw new SQLException("Trade file changed");
        if (paired) LedgerCheckpoint.verify(db);
    }

    @FunctionalInterface
    private interface Write<T> { T run(Connection db) throws SQLException; }

    private <T> T write(boolean creating, Write<T> action) throws SQLException {
        checkThread();
        lifetime.readLock().lock();
        try (var db = connect(); var sql = db.createStatement()) {
            // 取得写入权之后才核对订单和余额，避免两个地区都看到同一件未售的货物。
            sql.execute("BEGIN IMMEDIATE");
            try {
                if (!creating) verify(db);
                T result = action.run(db);
                if (paired) LedgerCheckpoint.changed(db);
                sql.execute("COMMIT");
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                try { sql.execute("ROLLBACK"); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        } finally {
            lifetime.readLock().unlock();
        }
    }

    private static PreparedStatement statement(Connection db, String sql, Object... parameters) throws SQLException {
        for (Object parameter : parameters) Objects.requireNonNull(parameter);
        var query = db.prepareStatement(sql);
        try {
            for (int i = 0; i < parameters.length; i++) {
                Object value = parameters[i];
                if (value instanceof byte[] bytes) query.setBytes(i + 1, bytes);
                else if (value instanceof Long amount) query.setLong(i + 1, amount);
                else query.setString(i + 1, value.toString());
            }
            return query;
        } catch (SQLException | RuntimeException | Error failure) {
            try { query.close(); } catch (SQLException close) { failure.addSuppressed(close); }
            throw failure;
        }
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
