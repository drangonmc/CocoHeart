package cn.hotcoco.cocoheart.trade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

/** 模拟升级前已提交但物品不完整的一单，不能挡住后续正常订单。 */
public final class OldOrderCheck {
    public static void main(String[] args) throws Exception {
        var dir = Files.createTempDirectory(Path.of("."), "historical-");
        var file = dir.resolve("trade #1 中文 %20.sqlite");
        var id = UUID.randomUUID();
        var seller = UUID.randomUUID();
        var buyer = UUID.randomUUID();
        var bad = UUID.randomUUID();
        var good = UUID.randomUUID();
        var mismatch = UUID.randomUUID();
        try (var book = TradeBook.create(file, id);
             var other = TradeBook.create(dir.resolve("other.sqlite"), id)) {
            require(!book.instance().equals(other.instance()));
            book.addAccount(seller, 10000);
            book.addAccount(buyer, 10000);
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath().toUri().toASCIIString() + "?mode=rw");
                 var sql = db.createStatement()) {
                sql.executeUpdate("INSERT INTO offer VALUES ('" + bad + "','" + seller + "',1,x'010203')");
                sql.executeUpdate("INSERT INTO receipt(id,offer,buyer,seller,price,result) VALUES ('" + bad
                        + "','" + bad + "','" + buyer + "','" + seller + "',1,'PAID')");
            }
            var tag = new CompoundTag();
            tag.putInt("DataVersion", 5023);
            tag.putInt("count", 7);
            tag.putString("id", "minecraft:diamond");
            var bytes = new java.io.ByteArrayOutputStream();
            NbtIo.writeCompressed(tag, bytes);
            book.offer(mismatch, seller, 50, bytes.toByteArray());
            require(book.buy(new TradeBook.Order(mismatch, mismatch, buyer, seller, 50)).result() == TradeBook.Result.PAID);
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath().toUri().toASCIIString() + "?mode=rw");
                 var sql = db.prepareStatement("UPDATE offer SET price=51 WHERE id=?")) {
                sql.setString(1, mismatch.toString());
                require(sql.executeUpdate() == 1);
            }
            book.offer(good, seller, 100, bytes.toByteArray());
            var order = new TradeBook.Order(good, good, buyer, seller, 100);
            require(book.buy(order).result() == TradeBook.Result.PAID);
            require(book.next(buyer, null).orElseThrow().order().equals(good));
            require(book.held(buyer).equals(java.util.List.of(bad, mismatch)));
            require(book.next(buyer, good).isEmpty());
            require(book.balance(buyer) == 9850 && book.balance(seller) == 10150);
            require(book.itemFor(bad, buyer).orElseThrow().length == 3);
        }
        try (var reopened = TradeBook.open(file, id)) {
            require(reopened.held(buyer).equals(java.util.List.of(bad, mismatch)));
            require("OFFER_MISMATCH".equals(reopened.heldReason(buyer, mismatch).orElseThrow()));
            require(reopened.heldReason(seller, mismatch).isEmpty());
            require("INVALID_ITEM".equals(reopened.heldReason(buyer, bad).orElseThrow()));
            require(reopened.next(buyer, null).orElseThrow().order().equals(good));
        }
        System.out.println("OLD_ORDER_OK isolated=2 deliveredNext=1 retained=2 distinctBooks=2");
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("old order");
    }
}
