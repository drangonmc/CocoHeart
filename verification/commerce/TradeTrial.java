package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import cn.hotcoco.cocoheart.trade.TradeBook;
import cn.hotcoco.cocoheart.trade.TradeIntake;
import cn.hotcoco.cocoheart.trade.TradeMailbox;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Container;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** 两地玩家，交易簿内已托管的一组带标记钻石。控制器只在指定位置中断本次进程。 */
public class TradeTrial extends JavaPlugin implements Listener {
    private static final UUID BOOK = new UUID(3, 1);
    private static final NamespacedKey MARK = NamespacedKey.fromString("trial:parcel");
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final String phase = System.getProperty("trial.phase");
    private final String cut = System.getProperty("trial.cut");
    private final AtomicInteger ready = new AtomicInteger();
    private volatile Player buyer;
    private volatile Player seller;
    private volatile byte[] escrow;
    private World world;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require(world.getName().equals("cocoheart_trial_trade") && Bukkit.getIp().equals("127.0.0.1"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY");
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        boolean west = "CocoWest".equals(p.getName());
        require(west || "CocoEast".equals(p.getName()), "actor");
        p.setInvulnerable(true);
        later(p, 7, () -> {
            if (first()) {
                p.teleportAsync(new Location(world, west ? -1535.5 : 1536.5, -60, 8.5)).thenAccept(ok -> {
                    require(ok, "travel");
                    later(p, 8, () -> prepare(p, west));
                });
            } else prepare(p, west);
        });
    }

    private boolean mixed() { return cut.equals("mixed"); }

    private void remember(Player player, String name) {
        if (!mixed()) return;
        try {
            var dir = ((CraftPlayer) player).getHandle().level().getServer().getPlayerList().playerIo.getPlayerDir();
            java.nio.file.Files.copy(dir.toPath().resolve(player.getUniqueId() + ".dat"), Path.of(name + ".copy"));
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("copy", failure);
        }
    }

    private void prepare(Player p, boolean west) {
        require(p.getLocation().getBlockX() == (west ? -1536 : 1536), "login position");
        require(regions.add(TickRegionScheduler.getCurrentRegion().id), "two owners");
        if (!first() && java.nio.file.Files.isRegularFile(Path.of("restore-markers.trial"))) {
            var block = world.getBlockAt(west ? -1534 : 1538, -60, 8);
            var expected = west ? Material.GOLD_BLOCK : Material.LAPIS_BLOCK;
            if (phase.equals("read")) block.setType(expected, false);
            require(block.getType() == expected, "restored landmark");
            getLogger().info("TRADE_MARK " + (west ? "west" : "east"));
        }
        if (west) {
            seller = p;
            if (first()) {
                // 模拟插件自有的库存。没有从玩家背包扣除又单独上架。
                if (physical()) p.getInventory().setItem(4, item());
                else escrow = item().serializeAsBytes();
                p.getInventory().setItem(7, new ItemStack(Material.EMERALD, 9));
                p.saveData();
            }
            if (mixed() && first()) remember(p, "sellerBefore");
            if (mixed() && !first() && p.getInventory().all(Material.DIAMOND).size() == 1) {
                require(item().equals(p.getInventory().getItem(4)), "wrong seller item");
                getLogger().warning("TRADE_STALE_SELLER admitted");
            }
            boolean inBag = physical() && (first() || phase.equals("read") && cut.equals("staged"));
            require(p.getInventory().all(Material.DIAMOND).size() == (inBag || mixed() && phase.equals("oldSeller") ? 1 : 0)
                    && new ItemStack(Material.EMERALD, 9).equals(p.getInventory().getItem(7)), "seller");
        } else {
            buyer = p;
            if (first()) {
                p.getPersistentDataContainer().set(MARK, PersistentDataType.INTEGER, 81);
                p.saveData();
            }
            if (mixed() && first()) remember(p, "buyerBefore");
            require(p.getPersistentDataContainer().getOrDefault(MARK, PersistentDataType.INTEGER, 0) == 81, "other plugin data");
        }
        if (mixed()) {
            getLogger().info("TRADE_ACTOR " + p.getName());
            if (!first() && (phase.equals("oldSeller") || phase.equals("afterMove"))) {
                if (ready.incrementAndGet() == 2) later(buyer, 2, () -> {
                    require(item().equals(barrel().getInventory().getItem(0)), "missing saved barrel");
                    if (phase.equals("afterMove")) require(item().equals(buyer.getInventory().getItem(0)), "old bag");
                    done("duplicate");
                });
                return;
            }
        }
        if (ready.incrementAndGet() == 2) {
            var order = new TradeBook.Order(new UUID(3, 2), new UUID(3, 3), buyer.getUniqueId(), seller.getUniqueId(), 1250);
            Bukkit.getAsyncScheduler().runNow(this, task -> trade(order));
        }
    }

    private void trade(TradeBook.Order order) {
        try {
            Class.forName("org.sqlite.JDBC");
            Path file = Path.of("trial.sqlite");
            TradeBook book = first() ? TradeBook.create(file, BOOK) : TradeBook.open(file, BOOK);
            if (first()) {
                book.addAccount(order.seller(), 10000);
                book.addAccount(order.buyer(), 10000);
                if (!physical()) book.offer(order.offer(), order.seller(), order.price(), escrow);
                if (Boolean.getBoolean("trial.busy")) busy(book, order, file);
            }
            if (mixed() && !first()) buy(book, order);
            else if (physical()) later(seller, 1, () -> intake(book, order));
            else buy(book, order);
        } catch (Exception e) {
            throw new IllegalStateException("trade failed", e);
        }
    }

    private boolean physical() { return mixed() || cut.equals("stock") || cut.equals("staged"); }

    private void intake(TradeBook book, TradeBook.Order order) {
        if (!first() && (!phase.equals("read") || cut.equals("stock"))) {
            require(seller.getInventory().all(Material.DIAMOND).isEmpty(), "debit was lost");
            activate(book, order, TradeIntake.resume(book, seller));
            return;
        }
        require(item().equals(seller.getInventory().getItem(4)), "deposit source");
        var draft = TradeIntake.begin(book, seller, 4, order.offer(), order.price());
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try {
                draft.stage();
                draft.stage();
                if (first() && cut.equals("staged")) {
                    done("staged");
                    return;
                }
                later(seller, 1, () -> {
                    var publication = draft.removeAndSave();
                    require(seller.getInventory().all(Material.DIAMOND).isEmpty(), "debit");
                    try {
                        draft.removeAndSave();
                        throw new AssertionError("second debit");
                    } catch (IllegalStateException expected) {
                        require(expected.getMessage().startsWith("Listing changed"), "different failure");
                    }
                    if (first() && !mixed()) done("debited");
                    else activate(book, order, publication);
                });
            } catch (Exception e) {
                throw new IllegalStateException("stage failed", e);
            }
        });
    }

    private void activate(TradeBook book, TradeBook.Order order, TradeIntake.Publication permission) {
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try {
                require(permission.offer().equals(order.offer()), "deposit identity");
                require(permission.publish() == (phase.equals("read") || mixed()), "publication count");
                require(!permission.publish(), "duplicate listing");
                buy(book, order);
            } catch (Exception e) {
                throw new IllegalStateException("publish failed", e);
            }
        });
    }

    protected void paymentRecorded(TradeBook.Order order, boolean replay, Player buyer, Player seller) throws Exception {}

    private void buy(TradeBook book, TradeBook.Order order) throws Exception {
        var receipt = book.buy(order);
        boolean retry = physical() && !mixed() ? phase.equals("again") : !first();
        require(receipt.result() == TradeBook.Result.PAID && receipt.replay() == retry, "duplicate purchase");
        require(book.balance(order.buyer()) == 8750 && book.balance(order.seller()) == 11250
                && book.itemFor(order.id(), order.seller()).isEmpty(), "balances");
        getLogger().info("TRADE_PAID buyer=8750 seller=11250 replay=" + receipt.replay());
        paymentRecorded(order, receipt.replay(), buyer, seller);
        if (first() && cut.equals("payment")) {
            done("pending");
            return;
        }
        later(buyer, 1, () -> request(book));
    }

    private void busy(TradeBook book, TradeBook.Order order, Path file) throws Exception {
        var started = new java.util.concurrent.CountDownLatch(2);
        var measuring = new java.util.concurrent.atomic.AtomicBoolean();
        var finished = new java.util.concurrent.atomic.AtomicBoolean();
        AtomicInteger east = new AtomicInteger(), west = new AtomicInteger();
        try (var connection = java.sql.DriverManager.getConnection("jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=rw");
             var sql = connection.createStatement()) {
            sql.execute("BEGIN IMMEDIATE");
            try {
                for (var p : java.util.List.of(buyer, seller)) {
                    var first = new java.util.concurrent.atomic.AtomicBoolean(true);
                    p.getScheduler().runAtFixedRate(this, task -> {
                        require(Bukkit.isOwnedByCurrentRegion(p), "tick ownership");
                        if (finished.get()) {
                            task.cancel();
                            return;
                        }
                        if (first.getAndSet(false)) started.countDown();
                        if (measuring.get()) (p == buyer ? east : west).incrementAndGet();
                    }, null, 1, 1);
                }
                require(started.await(5, java.util.concurrent.TimeUnit.SECONDS), "both regions");
                measuring.set(true);
                long start = System.nanoTime();
                try {
                    book.buy(order);
                    throw new IllegalStateException("payment accepted while busy");
                } catch (java.sql.SQLException expected) {
                    require(expected.getErrorCode() == 5, "expected SQLite busy");
                } finally {
                    measuring.set(false);
                }
                long elapsed = (System.nanoTime() - start) / 1_000_000;
                require(east.get() > 0 && west.get() > 0, "region progress");
                require(book.balance(order.buyer()) == 10000 && book.balance(order.seller()) == 10000
                        && book.lookup(order).isEmpty() && book.itemFor(order.id(), order.buyer()).isEmpty(), "busy changed data");
                getLogger().info("TRADE_BUSY elapsedMs=" + elapsed + " east=" + east.get() + " west=" + west.get()
                        + " buyer=10000 seller=10000 receipts=0");
            } finally {
                finished.set(true);
                sql.execute("ROLLBACK");
            }
        }
    }

    private void request(TradeBook book) {
        var request = TradeMailbox.begin(book, buyer);
        try {
            book.balance(buyer.getUniqueId());
            throw new AssertionError("database on game thread");
        } catch (IllegalStateException expected) {
            require(expected.getMessage().contains("outside the game tick"), "wrong error");
        } catch (java.sql.SQLException failure) {
            throw new IllegalStateException(failure);
        }
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try {
                var found = request.fetch();
                if (found.isPresent()) {
                    var parcel = found.orElseThrow();
                    var duplicate = request.fetch().orElseThrow();
                    later(buyer, 1, () -> receive(parcel, duplicate));
                } else later(buyer, 1, () -> {
                    require(!first() && !((cut.equals("payment") || cut.equals("death") || physical()) && phase.equals("read")), "missing parcel");
                    verify();
                    done("already");
                });
            } catch (Exception e) {
                throw new IllegalStateException("mailbox", e);
            }
        });
    }

    private void receive(TradeMailbox.Parcel parcel, TradeMailbox.Parcel duplicate) {
        if (mixed() && !first()) {
            require(phase.equals("oldBuyer") && buyer.getInventory().isEmpty()
                    && item().equals(barrel().getInventory().getItem(0)), "stale buyer");
            require(parcel.deliver() == TradeMailbox.Outcome.INSERTED && item().equals(buyer.getInventory().getItem(0))
                    && item().equals(barrel().getInventory().getItem(0)), "redelivery");
            done("duplicate");
            return;
        }
        require(first() || ((cut.equals("payment") || cut.equals("death") || physical()) && phase.equals("read")), "unexpected redelivery");
        if (first() && cut.equals("death")) {
            buyer.setHealth(0);
            require(buyer.isDead() && parcel.deliver() == TradeMailbox.Outcome.OLD_LOGIN, "death screen");
            require(buyer.getInventory().all(Material.DIAMOND).isEmpty(), "dead inventory");
            done("dead");
            return;
        }
        var bag = buyer.getInventory();
        require(bag.isEmpty(), "bag not empty");
        for (int i = 0; i < 36; i++) bag.setItem(i, new ItemStack(Material.DIRT, 64));
        require(parcel.deliver() == TradeMailbox.Outcome.FULL, "full bag");
        bag.clear();
        require(parcel.deliver() == TradeMailbox.Outcome.INSERTED
                && duplicate.deliver() == TradeMailbox.Outcome.CHANGED, "delivery count");
        require(item().equals(bag.getItem(0)) && bag.all(Material.DIAMOND).size() == 1, "one parcel");
        buyer.getPersistentDataContainer().remove(NamespacedKey.fromString("cocoheart:trade_receipts"));
        if (dropped()) {
            bag.setHeldItemSlot(0);
            require(buyer.dropItem(cut.equals("drop")), "player drop");
            later(buyer, 5, this::saveDestinationOnly);
        } else if (mixed() || cut.equals("barrel")) {
            remember(buyer, "buyerAfter");
            world.getBlockAt(1537, -60, 8).setType(Material.BARREL, false);
            buyer.openInventory(barrel().getInventory());
            later(buyer, 3, () -> {
                var user = ((CraftPlayer) buyer).getHandle();
                var menu = user.containerMenu;
                for (var slot : menu.slots) {
                    if (slot.container == user.getInventory() && slot.getContainerSlot() == 0) {
                        getLogger().info("TRADE_CLICK " + menu.containerId + " " + menu.getStateId() + " " + slot.index);
                        later(buyer, 24, this::saveDestinationOnly);
                        return;
                    }
                }
                throw new IllegalStateException("missing slot");
            });
        } else {
            buyer.saveData();
            verify();
            done("delivered");
        }
    }

    private void saveDestinationOnly() {
        buyer.closeInventory();
        verify();
        var level = ((CraftWorld) world).getHandle();
        level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(96, 0).save(false);
        MoonriseRegionFileIO.flush(level);
        done(cut);
    }

    private boolean dropped() {
        return cut.equals("drop") || cut.equals("drop-one");
    }

    // 防止重启后自动捡走，必须分别数出地上和背包里的货物。
    @EventHandler
    public void pickup(org.bukkit.event.entity.EntityPickupItemEvent event) {
        if (dropped()) event.setCancelled(true);
    }

    private void verify() {
        var bag = buyer.getInventory();
        if (dropped()) {
            var items = buyer.getNearbyEntities(10, 8, 10).stream()
                    .filter(org.bukkit.entity.Item.class::isInstance)
                    .map(org.bukkit.entity.Item.class::cast)
                    .filter(e -> e.getItemStack().getType() == Material.DIAMOND).toList();
            var expected = item();
            expected.setAmount(cut.equals("drop") ? 7 : 1);
            require(items.size() == 1 && items.getFirst().getItemStack().equals(expected)
                    && items.getFirst().getLocation().getBlockX() >> 4 == 96
                    && items.getFirst().getLocation().getBlockZ() >> 4 == 0, "dropped stack");
            var rest = item();
            rest.setAmount(6);
            require(cut.equals("drop") ? bag.all(Material.DIAMOND).isEmpty()
                    : bag.all(Material.DIAMOND).size() == 1 && rest.equals(bag.getItem(0)), "remaining stack");
            getLogger().info("TRADE_SPLIT ground=" + expected.getAmount() + " bag=" + (7 - expected.getAmount()));
        } else if (mixed() || cut.equals("barrel")) {
            var inv = barrel().getInventory();
            require(bag.all(Material.DIAMOND).isEmpty() && item().equals(inv.getItem(0))
                    && inv.all(Material.DIAMOND).size() == 1, "barrel");
        } else require(item().equals(bag.getItem(0)) && bag.all(Material.DIAMOND).size() == 1, "bag");
        require(buyer.getEnderChest().all(Material.DIAMOND).isEmpty() && buyer.getItemOnCursor().getType().isAir(), "duplicate");
    }

    private Container barrel() { return (Container) world.getBlockAt(1537, -60, 8).getState(); }
    private boolean first() { return phase.equals("write") || phase.equals("checkpoint"); }
    private void done(String result) { getLogger().info("TRADE_DONE " + phase + " " + result); }

    private static ItemStack item() {
        var item = new ItemStack(Material.DIAMOND, 7);
        item.editMeta(meta -> meta.getPersistentDataContainer().set(MARK, PersistentDataType.STRING, "one"));
        return item;
    }

    private void later(Player p, long delay, Runnable work) {
        p.getScheduler().runDelayed(this, job -> {
            require(p.isConnected() && Bukkit.isOwnedByCurrentRegion(p), "ownership");
            work.run();
        }, null, delay);
    }

    private static void require(boolean ok, String error) {
        if (!ok) throw new IllegalStateException("trade " + error);
    }
}
