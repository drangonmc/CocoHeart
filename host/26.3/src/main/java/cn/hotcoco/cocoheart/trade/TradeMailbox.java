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

    public enum Outcome { INSERTED, FULL, OLD_LOGIN, CHANGED, INVALID }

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
            this.previous = cursor(player, book, key);
        }

        /** 只能在后台调用，不接触在线玩家。 */
        public Optional<Parcel> fetch() throws SQLException {
            return book.next(buyer, previous).map(delivery -> new Parcel(this, delivery));
        }
    }

    public static final class Parcel {
        private final Request request;
        private final TradeBook.Delivery delivery;
        private volatile boolean invalid;

        private Parcel(Request request, TradeBook.Delivery delivery) {
            this.request = request;
            this.delivery = delivery;
        }

        public UUID order() { return delivery.order(); }

        /** 只在判定旧货物无法解码后，调用者才可在后台将其单独隔离。原始订单保留供核对。 */
        public void holdInvalid() throws SQLException {
            if (!invalid) throw new IllegalStateException("Not an invalid item");
            request.book.hold(delivery.order(), request.buyer);
        }

        /** 存档异常会向上抛出。结果不明确时重新核对本次领取，不能手动再发一份。 */
        public Outcome deliver() {
            Player player = request.session.get();
            if (player == null || Bukkit.getPlayer(request.buyer) != player) return Outcome.OLD_LOGIN;
            checkOwner(player);
            if (!player.isConnected() || player.isDead() || !player.isValid()
                    || ((CraftPlayer) player).getHandle().isRemoved()) return Outcome.OLD_LOGIN;
            if (invalid) return Outcome.INVALID;
            UUID current = cursor(player, request.book, request.key);
            if (!java.util.Objects.equals(request.previous, current)) return Outcome.CHANGED;
            ItemStack item;
            try {
                item = ItemStack.deserializeBytes(delivery.data());
                if (item.isEmpty() || item.getAmount() > item.getMaxStackSize()) throw new IllegalArgumentException("Invalid stack");
            } catch (RuntimeException error) {
                invalid = true;
                System.getLogger(TradeMailbox.class.getName()).log(System.Logger.Level.WARNING,
                        "CocoHeart: invalid delivery, hold this order for review " + order(), error);
                return Outcome.INVALID;
            }
            var bag = player.getInventory();
            int slot = bag.firstEmpty();
            if (slot < 0) return Outcome.FULL;
            var user = (CraftPlayer) player;
            CompoundTag old = TradeIntake.state(player, request.book);
            CompoundTag updated = TradeIntake.bound(old, request.book);
            updated.putString(request.key, delivery.order().toString());
            bag.setItem(slot, item);
            try {
                user.getHandle().cocoheart$tradeState = updated;
                ItemHandoffs.trade(user.getHandle());
            } catch (RuntimeException | Error failure) {
                bag.setItem(slot, null);
                user.getHandle().cocoheart$tradeState = old;
                throw failure;
            }
            player.saveData();
            return Outcome.INSERTED;
        }
    }

    public static Request begin(TradeBook book, Player player) {
        TradeIntake.requireOwner(player);
        return new Request(book, player);
    }

    private static void checkOwner(Player player) {
        if (!Bukkit.isOwnedByCurrentRegion(player)) throw new IllegalStateException("Wrong player region");
    }

    private static UUID cursor(Player player, TradeBook book, String key) {
        CompoundTag data = TradeIntake.state(player, book);
        if (data == null || !data.contains(key)) return null;
        return UUID.fromString(data.getString(key).orElseThrow());
    }
}
