package cn.hotcoco.cocoheart.trade;

import cn.hotcoco.cocoheart.items.ItemHandoffs;
import java.lang.ref.WeakReference;
import java.sql.SQLException;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** 先在后台冻结报价，再回到原玩家地区取走整组货物。只有玩家档确认后，才允许后台公开出售。 */
public final class TradeIntake {
    private TradeIntake() {}

    public static Draft begin(TradeBook book, Player seller, int slot, UUID offer, long price) {
        requireOwner(seller);
        if (slot < 0 || slot >= 36 || price <= 0 || offer == null) throw new IllegalArgumentException("Invalid listing");
        ItemStack stack = seller.getInventory().getItem(slot);
        if (stack == null || stack.isEmpty() || stack.getAmount() > stack.getMaxStackSize()) {
            throw new IllegalArgumentException("Expected a complete stack");
        }
        return new Draft(book, seller, slot, offer, price, stack.clone());
    }

    public static final class Draft {
        private final TradeBook book;
        private final UUID seller;
        private final UUID offer;
        private final WeakReference<Player> session;
        private final int slot;
        private final long price;
        private final ItemStack expected;
        private final byte[] data;
        private final String previous;
        private final UUID previousHere;
        private volatile boolean staged;

        private Draft(TradeBook book, Player player, int slot, UUID offer, long price, ItemStack stack) {
            this.book = book;
            this.seller = player.getUniqueId();
            this.session = new WeakReference<>(player);
            this.offer = offer;
            this.slot = slot;
            this.price = price;
            this.expected = stack;
            this.data = stack.serializeAsBytes();
            var state = state(player, book);
            this.previous = state.getStringOr("lastDeposit", "");
            this.previousHere = pending(state, book);
            if (offer.equals(previousHere)) throw new IllegalArgumentException("Resume the prior deposit");
        }

        public void stage() throws SQLException {
            book.stage(offer, seller, price, data, previousHere);
            staged = true;
        }

        public Publication removeAndSave() {
            Player player = session.get();
            requireOwner(player);
            if (!staged) throw new IllegalStateException("Stage the offer first");
            var user = ((CraftPlayer) player).getHandle();
            var old = state(player, book);
            var bag = player.getInventory();
            if (!previous.equals(old.getStringOr("lastDeposit", "")) || !expected.equals(bag.getItem(slot))) {
                throw new IllegalStateException("Listing changed, nothing removed");
            }
            var updated = bound(old, book);
            updated.putString("deposit/" + book.id(), offer.toString());
            updated.putString("lastDeposit", book.instance() + "/" + offer);
            bag.setItem(slot, null);
            try {
                user.cocoheart$tradeState = updated;
                ItemHandoffs.trade(user);
            } catch (RuntimeException | Error ex) {
                user.cocoheart$tradeState = old;
                bag.setItem(slot, expected.clone());
                throw ex;
            }
            // 一旦进入存盘，结果可能不明确。不能补发或第二次扣货，重新保存并按原编号核对。
            player.saveData();
            return new Publication(book, seller, offer);
        }
    }

    public static final class Publication {
        private final TradeBook book;
        private final UUID seller;
        private final UUID offer;

        private Publication(TradeBook book, UUID seller, UUID offer) {
            this.book = book;
            this.seller = seller;
            this.offer = offer;
        }

        public UUID offer() { return offer; }
        public boolean publish() throws SQLException { return book.publish(seller, offer); }
    }

    /** 重登后先检查卖家档已经记录了扣除。没有扣除记录时绝不能把草稿当作商品。 */
    public static Publication resume(TradeBook book, Player seller) {
        requireOwner(seller);
        UUID offer = pending(state(seller, book), book);
        if (offer == null) throw new IllegalStateException("No saved deposit");
        seller.saveData();
        return new Publication(book, seller.getUniqueId(), offer);
    }

    private static UUID pending(CompoundTag state, TradeBook book) {
        String key = "deposit/" + book.id();
        return state.contains(key) ? UUID.fromString(state.getString(key).orElseThrow()) : null;
    }

    static void requireOwner(Player player) {
        if (player == null || !Bukkit.isOwnedByCurrentRegion(player) || !player.isConnected() || player.isDead()
                || !player.isValid() || Bukkit.getPlayer(player.getUniqueId()) != player
                || ((CraftPlayer) player).getHandle().isRemoved()) throw new IllegalStateException("Inactive trade player");
    }

    static CompoundTag state(Player player, TradeBook book) {
        var state = ((CraftPlayer) player).getHandle().cocoheart$tradeState;
        if (state == null) return new CompoundTag();
        String key = "book/" + book.id();
        if (state.contains("invalid") || state.contains(key) && !book.instance().equals(state.getStringOr(key, ""))) {
            throw new IllegalStateException("Trade history needs operator review");
        }
        return state;
    }

    static CompoundTag bound(CompoundTag state, TradeBook book) {
        CompoundTag result = state.copy();
        result.putString("book/" + book.id(), book.instance());
        return result;
    }
}
