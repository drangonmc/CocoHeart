package cn.hotcoco.cocoheart.trade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

/** 同一账本的早期副本没有上一项寄存，不能让新上架把旧线索挤掉。 */
public final class SellerHistoryCheck {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory(Path.of("."), "seller-history-");
        var seller = UUID.randomUUID();
        var other = UUID.randomUUID();
        var previous = UUID.randomUUID();
        var next = UUID.randomUUID();
        var id = UUID.randomUUID();
        var tag = new CompoundTag();
        tag.putInt("DataVersion", 5023);
        tag.putInt("count", 7);
        tag.putString("id", "minecraft:diamond");
        var bytes = new java.io.ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, bytes);
        byte[] item = bytes.toByteArray();
        try (var book = TradeBook.create(dir.resolve("current.sqlite"), id)) {
            book.addAccount(seller, 10000);
            book.addAccount(other, 10000);
            Files.copy(dir.resolve("current.sqlite"), dir.resolve("earlier.sqlite"));
            Files.copy(dir.resolve("current.sqlite.checkpoint"), dir.resolve("earlier.sqlite.checkpoint"));
            book.stage(previous, seller, 1250, item, null);
            if (!book.publish(seller, previous)) throw new AssertionError("not published");
            try (var earlier = TradeBook.open(dir.resolve("earlier.sqlite"), id)) {
                if (!book.instance().equals(earlier.instance())) throw new AssertionError("changed identity");
                reject(earlier, previous, seller, next, item);
            }
            reject(book, previous, other, next, item);
            book.stage(next, seller, 1250, item, previous);
            if (!book.publish(seller, next)) throw new AssertionError("valid next offer blocked");
        }
        System.out.println("SELLER_HISTORY_OK old=blocked wrongOwner=blocked current=published");
    }

    private static void reject(TradeBook book, UUID previous, UUID seller, UUID next, byte[] item) throws Exception {
        try {
            book.stage(next, seller, 1250, item, previous);
            throw new AssertionError("accepted seller history with no matching previous offer");
        } catch (IllegalStateException expected) {
            if (!expected.getMessage().contains("Previous deposit")) throw expected;
        }
    }
}
