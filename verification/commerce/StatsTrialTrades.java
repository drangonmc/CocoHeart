package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.trade.TradeBook;
import cn.hotcoco.cocoheart.trade.TradeMailbox;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerInput;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Barrel;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** 四个试验买家各自真实成交一次，重登后把货移入自己的桶。旁观者不做交易。 */
public final class StatsTrialTrades extends StatsTrial {
    @Override
    protected void beforeReady(Player player, int index, Runnable next) {
        if (index > 0 && index < 4) {
            next.run();
            return;
        }
        check(Bukkit.isOwnedByCurrentRegion(player));
        String phase = System.getProperty("trial.phase");
        var cargo = new ItemStack(Material.DIAMOND, 3 + index);
        var point = player.getLocation().getBlock().getRelative(0, 0, 2);
        if ("seed".equals(phase)) {
            point.setType(Material.BARREL, false);
            UUID buyer = player.getUniqueId();
            byte[] bytes = cargo.serializeAsBytes();
            async(() -> {
                var book = TradeBook.create(Path.of("order-" + index + ".sqlite"), new UUID(7, index));
                var seller = new UUID(9, index);
                var order = new TradeBook.Order(new UUID(10, index), new UUID(11, index), buyer, seller, 1250);
                check(book.addAccount(buyer, 10000) && book.addAccount(seller, 10000));
                check(book.offer(order.offer(), seller, 1250, bytes) && book.buy(order).result() == TradeBook.Result.PAID);
                check(book.balance(buyer) == 8750 && book.balance(seller) == 11250);
                later(player, () -> {
                    var request = TradeMailbox.begin(book, player);
                    async(() -> {
                        var parcel = request.fetch().orElseThrow();
                        later(player, () -> {
                            check(parcel.deliver() == TradeMailbox.Outcome.INSERTED);
                            check(cargo.equals(player.getInventory().getItem(0)));
                            next.run();
                        });
                    });
                });
            });
            return;
        }
        check(point.getType() == Material.BARREL);
        if ("stall".equals(phase)) {
            check(cargo.equals(player.getInventory().getItem(0)));
            var user = ((CraftPlayer) player).getHandle();
            var pos = new BlockPos(point.getX(), point.getY(), point.getZ());
            check(user.openMenu((MenuProvider) user.level().getBlockEntity(pos)).isPresent());
            var menu = user.containerMenu;
            var source = menu.slots.stream().filter(s -> s.container == user.getInventory()
                    && s.getContainerSlot() == 0).findFirst().orElseThrow();
            menu.clicked(source.index, 0, ContainerInput.QUICK_MOVE, user);
            user.closeContainer();
        }
        var box = ((Barrel) point.getState()).getInventory();
        check(cargo.equals(box.getItem(0)) && box.all(Material.DIAMOND).size() == 1
                && player.getInventory().all(Material.DIAMOND).isEmpty());
        getLogger().info("TRADED_BARREL " + phase + " " + index);
        next.run();
    }

    private interface Job { void run() throws Exception; }

    private void async(Job action) {
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try { action.run(); }
            catch (Exception failure) { throw new IllegalStateException("trade preparation", failure); }
        });
    }

    private void later(Player player, Runnable work) {
        player.getScheduler().runDelayed(this, job -> {
            check(Bukkit.isOwnedByCurrentRegion(player) && player.isConnected());
            work.run();
        }, null, 1);
    }

    private static void check(boolean ok) {
        if (!ok) throw new IllegalStateException("traded player");
    }
}
