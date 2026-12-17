package cn.hotcoco.cocoheart.trade;

import java.lang.ref.WeakReference;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Bukkit;
import net.minecraft.nbt.CompoundTag;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import cn.hotcoco.cocoheart.items.ItemHandoffs;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * 一次只取最早一笔。发放标记与物品一起放进同一份玩家档，每本账只留最后一单。
 * 调用方在玩家所属地区开始，后台查询，再让原玩家的调度器执行交付。
 */
public final class TradeMailbox {
    private TradeMailbox() {}

    public enum Outcome { INSERTED, FULL, OLD_LOGIN, CHANGED }

    public static final class Request {
        private final WeakReference<Player> session;
        private final TradeBook book;
        private final String key;
        private final UUID buyer;
        private final UUID previous;

        private Request(TradeBook book, Player player) {
            this.session = new WeakReference<>(player);
            this.book = book;
            this.buyer = player.getUniqueId();
            this.key = book.id().toString();
            this.previous = cursor(player, key);
        }

        /** 只能在后台调用，不接触在线玩家。 */
        public Optional<Parcel> fetch() throws SQLException {
            return book.next(buyer, previous).map(delivery -> new Parcel(this, delivery));
        }
    }

    public static final class Parcel {
        private final Request request;
        private final TradeBook.Delivery delivery;

        private Parcel(Request request, TradeBook.Delivery delivery) {
            this.request = request;
            this.delivery = delivery;
        }

        public UUID order() { return delivery.order(); }

        /** INSERTED 表示本次背包已放入。仍需在玩家所属地区保存，不能把此结果当作磁盘确认。 */
        public Outcome deliver() {
            Player player = request.session.get();
            if (player == null || Bukkit.getPlayer(request.buyer) != player) return Outcome.OLD_LOGIN;
            checkOwner(player);
            if (!player.isConnected()) return Outcome.OLD_LOGIN;
            UUID current = cursor(player, request.key);
            if (!java.util.Objects.equals(request.previous, current)) return Outcome.CHANGED;
            ItemStack item = ItemStack.deserializeBytes(delivery.data());
            if (item.isEmpty() || item.getAmount() > item.getMaxStackSize()) {
                throw new IllegalStateException("Invalid escrowed stack");
            }
            var bag = player.getInventory();
            int slot = bag.firstEmpty();
            if (slot < 0) return Outcome.FULL;
            var user = (CraftPlayer) player;
            var data = user.getPersistentDataContainer().getRaw();
            CompoundTag old = receipts(user);
            CompoundTag updated = old == null ? new CompoundTag() : old.copy();
            updated.putString(request.key, delivery.order().toString());
            bag.setItem(slot, item);
            try {
                data.put(ItemHandoffs.TRADE_RECEIPTS, updated);
                ItemHandoffs.trade(user.getHandle());
            } catch (RuntimeException failure) {
                bag.setItem(slot, null);
                if (old == null) data.remove(ItemHandoffs.TRADE_RECEIPTS);
                else data.put(ItemHandoffs.TRADE_RECEIPTS, old);
                throw failure;
            }
            return Outcome.INSERTED;
        }
    }

    public static Request begin(TradeBook book, Player player) {
        checkOwner(player);
        if (!player.isConnected() || Bukkit.getPlayer(player.getUniqueId()) != player) {
            throw new IllegalStateException("Inactive trade recipient");
        }
        return new Request(book, player);
    }

    private static void checkOwner(Player player) {
        if (!Bukkit.isOwnedByCurrentRegion(player)) throw new IllegalStateException("Wrong player region");
    }

    private static CompoundTag receipts(CraftPlayer user) {
        var value = user.getPersistentDataContainer().getRaw().get(ItemHandoffs.TRADE_RECEIPTS);
        if (value == null) return null;
        if (value instanceof CompoundTag tag) return tag;
        throw new IllegalStateException("Unreadable player trade receipt");
    }

    private static UUID cursor(Player player, String key) {
        CompoundTag data = receipts((CraftPlayer) player);
        if (data == null || !data.contains(key)) return null;
        return UUID.fromString(data.getString(key).orElseThrow());
    }
}
