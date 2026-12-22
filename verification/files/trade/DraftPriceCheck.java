package cn.hotcoco.cocoheart.trade;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

/** 非正价在扣货前就必须失败，不能留下占用卖家的草稿。 */
public final class DraftPriceCheck {
    public static void main(String[] args) throws Exception {
        var file = Files.createTempDirectory(Path.of("."), "price-").toAbsolutePath().resolve("ledger.sqlite");
        var id = UUID.randomUUID();
        var seller = UUID.randomUUID();
        var cargo = new CompoundTag();
        cargo.putInt("DataVersion", 5023);
        cargo.putString("id", "minecraft:diamond");
        cargo.putInt("count", 7);
        var bytes = new ByteArrayOutputStream();
        NbtIo.writeCompressed(cargo, bytes);
        var item = bytes.toByteArray();
        try (var book = TradeBook.create(file, id)) {
            book.addAccount(seller, 1000);
            for (long price : new long[]{0, -5, Long.MIN_VALUE}) {
                try {
                    book.stage(UUID.randomUUID(), seller, price, item, null);
                    throw new AssertionError("invalid price staged " + price);
                } catch (IllegalArgumentException expected) {
                    if (!expected.getMessage().contains("price")) throw expected;
                }
            }
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
                 var insert = db.prepareStatement("INSERT INTO intake VALUES(?,?,?,?)")) {
                for (long price : new long[]{0, -1, 1}) {
                    insert.setString(1, UUID.randomUUID().toString());
                    insert.setString(2, seller.toString());
                    insert.setLong(3, price);
                    insert.setBytes(4, price == 1 ? new byte[0] : item);
                    try {
                        insert.executeUpdate();
                        throw new AssertionError("invalid intake row");
                    } catch (SQLException refused) {
                        if (!refused.getMessage().contains("CHECK")) throw refused;
                    }
                }
            }
        }
        try (var book = TradeBook.open(file, id)) {
            var next = UUID.randomUUID();
            book.stage(next, seller, 1, item, null);
            book.stage(next, seller, 1, item, null);
            if (!book.publish(seller, next) || book.publish(seller, next) || book.balance(seller) != 1000) {
                throw new AssertionError("valid draft blocked or duplicated");
            }
        }
        System.out.println("DRAFT_PRICE_OK rejected=3 constraints=3 reopen=true");
    }
}
