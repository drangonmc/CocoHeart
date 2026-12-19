package cn.hotcoco.cocoheart.trade;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

/** 连玩家和核对目录一起还原，申请新编号仍不能跳过已发布的实物寄存。 */
public final class DepositRollbackCheck {
    private static final UUID SELLER = UUID.randomUUID();

    private static boolean blocked(TradeBook book, UUID reported, byte[] data) throws Exception {
        try {
            book.stage(UUID.randomUUID(), SELLER, 1250, data, reported);
            return false;
        } catch (IllegalStateException expected) {
            if (!expected.getMessage().contains("Previous deposit")) throw expected;
            return true;
        }
    }

    public static void main(String[] args) throws Exception {
        var file = Files.createTempDirectory(Path.of("."), "deposit-").resolve("local.sqlite");
        var id = UUID.randomUUID();
        var tag = new CompoundTag();
        tag.putInt("DataVersion", 5023);
        tag.putString("id", "minecraft:diamond");
        tag.putInt("count", 7);
        var bytes = new ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, bytes);
        var item = bytes.toByteArray();
        var first = UUID.randomUUID();
        var second = UUID.randomUUID();
        try (var book = TradeBook.create(file, id)) {
            book.addAccount(SELLER, 10000);
            // 插件已托管的报价没有对应的背包扣货，不能用它推断玩家寄存进度。
            book.offer(UUID.randomUUID(), SELLER, 1250, item);
            book.stage(first, SELLER, 1250, item, null);
            if (!book.publish(SELLER, first)) throw new AssertionError();
        }
        try (var book = TradeBook.open(file, id)) {
            boolean absent = blocked(book, null, item);
            book.stage(second, SELLER, 1250, item, first);
            if (!book.publish(SELLER, second) || book.publish(SELLER, first)) throw new AssertionError();
            boolean old = blocked(book, first, item);
            book.stage(UUID.randomUUID(), SELLER, 1250, item, second);
            System.out.println("DEPOSIT_ROLLBACK missingBlocked=" + absent + " olderBlocked=" + old + " current=accepted");
            if (!absent || !old) throw new AssertionError("seller rolled back");
        }
    }
}
