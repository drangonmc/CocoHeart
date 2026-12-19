package cn.hotcoco.cocoheart.trade;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

/** 一个卖家的待扣货草稿不能被第二份盖过。测试跨连接重试、另一卖家和旧库遗留的多份草稿。 */
public final class PendingDepositCheck {
    private static final UUID SELLER = UUID.randomUUID(), OTHER = UUID.randomUUID(), BOOK = UUID.randomUUID();
    private static final UUID FIRST = UUID.randomUUID(), SECOND = UUID.randomUUID(), THIRD = UUID.randomUUID();

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("pending listing invariant");
    }

    private static byte[] cargo() throws Exception {
        var nbt = new CompoundTag();
        nbt.putInt("DataVersion", 5023);
        nbt.putString("id", "minecraft:diamond");
        nbt.putInt("count", 7);
        var bytes = new ByteArrayOutputStream();
        NbtIo.writeCompressed(nbt, bytes);
        return bytes.toByteArray();
    }

    private static boolean rejected(TradeBook book, UUID next, UUID prev, byte[] item) throws SQLException {
        try {
            book.stage(next, SELLER, 1250, item, prev);
            return false;
        } catch (IllegalStateException expected) {
            return expected.getMessage().contains("Complete the previous deposit first");
        }
    }

    private static TradeBook create(Path path, byte[] item) throws Exception {
        var book = TradeBook.create(path, BOOK);
        require(book.addAccount(SELLER, 10000) && book.addAccount(OTHER, 10000));
        book.stage(FIRST, SELLER, 1250, item, null);
        return book;
    }

    public static void main(String[] args) throws Exception {
        var home = Files.createTempDirectory(Path.of("."), "pending-");
        var item = cargo();
        var file = home.resolve("active.sqlite");
        boolean concurrent, stale, current, ambiguous;
        try (var book = create(file, item); var another = TradeBook.open(file, BOOK)) {
            another.stage(FIRST, SELLER, 1250, item, null);
            concurrent = rejected(another, SECOND, null, item);
            another.stage(UUID.randomUUID(), OTHER, 1250, item, null);
            if (concurrent) require(book.publish(SELLER, FIRST));
        }
        file = home.resolve("returned.sqlite");
        try (var book = create(file, item)) {
            require(book.publish(SELLER, FIRST));
            book.stage(SECOND, SELLER, 1250, item, FIRST);
        }
        try (var book = TradeBook.open(file, BOOK)) {
            current = rejected(book, THIRD, SECOND, item);
            stale = rejected(book, THIRD, FIRST, item);
            if (stale) {
                book.stage(SECOND, SELLER, 1250, item, FIRST);
                require(book.publish(SELLER, SECOND) && !book.publish(SELLER, FIRST));
                var refund = UUID.randomUUID();
                require(book.cancelOffer(SECOND, SELLER, refund) && !book.cancelOffer(SECOND, SELLER, refund));
                require(book.next(SELLER, null).orElseThrow().order().equals(refund));
                require(book.next(SELLER, refund).isEmpty());
                book.stage(THIRD, SELLER, 1250, item, SECOND);
                require(book.publish(SELLER, THIRD) && book.balance(SELLER) == 10000);
            }
        }
        file = home.resolve("previous-version.sqlite");
        try (var book = create(file, item)) {
            require(book.balance(SELLER) == 10000);
        }
        // 只在临时旧库中还原曾经允许的两份草稿。次序未知，不能猜哪份已扣货。
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
             var sql = db.prepareStatement("INSERT INTO intake SELECT ?,seller,price,item FROM intake")) {
            sql.setString(1, SECOND.toString());
            require(sql.executeUpdate() == 1);
        }
        try (var book = TradeBook.open(file, BOOK)) {
            try {
                book.publish(SELLER, SECOND);
                book.publish(SELLER, FIRST);
                ambiguous = false;
            } catch (IllegalStateException expected) {
                ambiguous = expected.getMessage().contains("Multiple pending deposits");
            }
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
             var sql = db.createStatement(); var rows = sql.executeQuery(
                     "SELECT (SELECT count(*) FROM intake),(SELECT count(*) FROM offer),(SELECT count(*) FROM last_deposit)")) {
            require(rows.next());
            ambiguous &= rows.getInt(1) == 2 && rows.getInt(2) == 0 && rows.getInt(3) == 0;
        }
        System.out.println("PENDING_DEPOSIT secondBlocked=" + concurrent + " staleBlocked=" + stale
                + " resumeMessage=" + current + " legacyPreserved=" + ambiguous);
        require(concurrent && stale && current && ambiguous);
    }
}
