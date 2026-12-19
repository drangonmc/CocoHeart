package cn.hotcoco.cocoheart.trade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.SQLException;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

/** 实物已卖给甲。只还原上架未成交时的账本，不能让乙重买，也不能允许卖家重新扣货。 */
public final class LedgerRestoreCheck {
    private static final UUID SELLER = UUID.randomUUID(), FIRST = UUID.randomUUID(), SECOND = UUID.randomUUID();
    private static final UUID BOOK = UUID.randomUUID(), OFFER = UUID.randomUUID();
    private static TradeBook.Order order(UUID buyer) {
        return new TradeBook.Order(UUID.randomUUID(), OFFER, buyer, SELLER, 1250);
    }

    private static void require(boolean valid) {
        if (!valid) throw new AssertionError("unexpected ledger state");
    }

    private static void reject(Path file) throws Exception {
        try (var restored = TradeBook.open(file, BOOK)) {
            restored.stage(UUID.randomUUID(), SELLER, 1250, item(), OFFER);
            var second = restored.buy(order(SECOND));
            System.out.println("ROLLBACK_ACCEPTED second=" + second.result() + " balance=" + restored.balance(SECOND));
            throw new AssertionError("old or incomplete ledger admitted");
        } catch (SQLException expected) {
            if (!expected.getMessage().contains("checkpoint")) throw expected;
        }
    }

    private static byte[] item() throws Exception {
        var tag = new CompoundTag();
        tag.putInt("DataVersion", 5023);
        tag.putString("id", "minecraft:diamond");
        tag.putInt("count", 7);
        var buf = new java.io.ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, buf);
        return buf.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory(Path.of("."), "ledger-");
        var file = dir.resolve("trade # 中文 %.sqlite");
        var proof = file.resolveSibling(file.getFileName() + ".checkpoint");
        var earlier = dir.resolve("pre-sale");
        var paid = dir.resolve("paid");
        var request = order(FIRST);
        try (var book = TradeBook.create(file, BOOK)) {
            for (var id : java.util.List.of(SELLER, FIRST, SECOND)) require(book.addAccount(id, 10000));
            book.stage(OFFER, SELLER, 1250, item(), null);
            require(book.publish(SELLER, OFFER));
            Files.copy(file, earlier);
            if (Files.isRegularFile(proof)) Files.copy(proof, dir.resolve("pre-proof"));
            require(book.buy(request).result() == TradeBook.Result.PAID);
            require(book.buy(request).replay());
            require(book.next(FIRST, null).orElseThrow().order().equals(request.id()));
            Files.copy(file, paid);
        }
        Files.copy(earlier, file, StandardCopyOption.REPLACE_EXISTING);
        reject(file);
        require(Files.mismatch(earlier, file) == -1);
        var held = Files.move(proof, dir.resolve("paid-proof"));
        reject(file);
        require(Files.notExists(proof));
        Files.copy(dir.resolve("pre-proof"), proof);
        try (var fork = TradeBook.open(file, BOOK)) {
            require(fork.buy(order(SECOND)).result() == TradeBook.Result.PAID);
        }
        // 相同交易笔数但不同买家，单用计数会误判。
        Files.copy(paid, file, StandardCopyOption.REPLACE_EXISTING);
        reject(file);
        Files.copy(held, proof, StandardCopyOption.REPLACE_EXISTING);
        try (var book = TradeBook.open(file, BOOK)) {
            require(book.balance(FIRST) == 8750 && book.balance(SECOND) == 10000 && book.balance(SELLER) == 11250);
            require(book.buy(request).replay());
            require(book.buy(order(SECOND)).result() == TradeBook.Result.SOLD);
        }
        System.out.println("LEDGER_RESTORE_OK preSale=blocked missing=blocked divergent=blocked previous=paid second=sold");
    }
}
