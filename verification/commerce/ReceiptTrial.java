package trial;

import cn.hotcoco.cocoheart.data.ReceiptService;
import cn.hotcoco.cocoheart.data.ReceiptService.Book;
import cn.hotcoco.cocoheart.data.ReceiptService.Receipt;
import cn.hotcoco.cocoheart.data.ReceiptService.Result;
import cn.hotcoco.cocoheart.data.ReceiptService.Space;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

import java.sql.SQLException;
import java.util.UUID;

/** 两份单独编译、只有 API 依赖的消费者，另有一份未授权的对照。 */
public final class ReceiptTrial extends JavaPlugin {
    private static final UUID ID = new UUID(11L, 1L);
    private static final UUID ACTOR = new UUID(22L, 2L);
    private ReceiptService service;
    private Book own;
    private Book shared;

    public Book privateBook() { return own; }

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()), "loopback");
        service = Bukkit.getServicesManager().load(ReceiptService.class);
        require(service != null, "service");
        if (getName().equals("Outside")) {
            expectClosed(() -> service.open(Space.SHARED));
            getLogger().info("BOOK_DENIED");
            return;
        }
        own = service.open(Space.PRIVATE);
        shared = service.open(Space.SHARED);
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            require(Bukkit.isGlobalTickThread(), "expected global tick");
            expectGameThread(() -> own.find(ID));
            var world = Bukkit.getWorld("cocoheart_trial_receipts");
            require(world != null, "test world");
            world.setChunkForceLoaded(0, 0, true);
            Bukkit.getRegionScheduler().execute(this, world, 0, 0, () -> {
                require(!Bukkit.isGlobalTickThread() && Bukkit.isOwnedByCurrentRegion(world, 0, 0),
                        "expected owning region");
                expectGameThread(() -> own.find(ID));
                expectGameThread(() -> shared.record(new UUID(91L, 74L), new Receipt(ACTOR, 121)));
                getLogger().info("BOOK_REGION_BLOCKED " + getName() + " primary=" + Bukkit.isPrimaryThread());
                runBusiness();
            });
        });
    }

    private void runBusiness() {
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try {
                boolean read = Boolean.getBoolean("trial.read");
                Receipt value = new Receipt(ACTOR, getName().equals("EastShelf") ? 11 : 23);
                require(own.find(ID).equals(read ? java.util.Optional.of(value) : java.util.Optional.empty()), "restart");
                require(own.record(ID, value) == (read ? Result.REPEATED : Result.ADDED), "private");
                require(own.record(ID, new Receipt(ACTOR, 32)) == Result.CONFLICT, "changed price");
                require(own.record(ID, new Receipt(ID, value.amount())) == Result.CONFLICT, "changed player");
                var common = new Receipt(ACTOR, 51);
                var result = shared.record(ID, common);
                require(shared.find(ID).orElseThrow().equals(common), "shared");
                require(own.find(ID).orElseThrow().equals(value), "separate");
                getLogger().info("BOOK_OK " + getName() + " private=" + value.amount() + " shared=" + result);
            } catch (SQLException failure) {
                throw new IllegalStateException(failure);
            }
        });
    }

    private static void expectGameThread(Request job) {
        try {
            job.run();
        } catch (IllegalStateException expected) {
            require("Receipt session closed or called on a game thread".equals(expected.getMessage()),
                    "unexpected refusal");
            return;
        } catch (SQLException unexpected) {
            throw new IllegalStateException("entered database", unexpected);
        }
        throw new IllegalStateException("game thread access not refused");
    }

    @Override
    public void onDisable() {
        if (own != null) {
            expectClosed(() -> service.open(Space.PRIVATE));
            getLogger().info("BOOK_NO_REOPEN " + getName());
        }
    }

    // 在临时库被独立连接占用时，确认操作已进入，再停用。不得在地区线程等待数据库。
    public void startBlockedWrite() {
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try {
                var outcome = own.record(new UUID(11L, 2L), new Receipt(ACTOR, 67));
                require(outcome == Result.ADDED, "busy insert");
                System.out.println("BOOK_FINISHED_IN_FLIGHT");
            } catch (SQLException failed) {
                throw new IllegalStateException(failed);
            }
        });
    }

    private void stopWhileBusy(org.bukkit.plugin.Plugin east, Book old, String target) throws ReflectiveOperationException {
        var active = old.getClass().getDeclaredField("active");
        active.setAccessible(true);
        east.getClass().getMethod("startBlockedWrite").invoke(east);
        var tries = new java.util.concurrent.atomic.AtomicInteger();
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
            try {
                require(tries.incrementAndGet() <= 80, "operation never started");
                synchronized (old) {
                    if (active.getInt(old) == 0) return;
                }
                task.cancel();
                var stop = "provider".equals(target) ? Bukkit.getPluginManager().getPlugin("CocoHeartReceipts") : east;
                require(stop != null && stop.isEnabled(), "missing target");
                Bukkit.getPluginManager().disablePlugin(stop);
                require(!stop.isEnabled() && !old.stopped().toCompletableFuture().isDone(), "did not wait for writer");
                getLogger().info("BOOK_CLOSED_WITH_PENDING_WRITE");
                Bukkit.getAsyncScheduler().runNow(this, job -> {
                    expectClosed(() -> old.find(ID));
                    old.stopped().toCompletableFuture().orTimeout(15, java.util.concurrent.TimeUnit.SECONDS).join();
                    if ("provider".equals(target)) expectClosed(() -> own.find(ID));
                    else {
                        try { require(own.find(ID).orElseThrow().amount() == 23, "unrelated shelf"); }
                        catch (SQLException failure) { throw new IllegalStateException(failure); }
                    }
                    getLogger().info("BOOK_RELEASED");
                });
            } catch (ReflectiveOperationException failed) {
                throw new IllegalStateException(failed);
            }
        }, 1, 1);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || !getName().equals("WestShelf")) return false;
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            try {
                var east = Bukkit.getPluginManager().getPlugin("EastShelf");
                Book old = (Book) east.getClass().getMethod("privateBook").invoke(east);
                require(!old.stopped().toCompletableFuture().isDone(), "stopped early");
                String during = System.getProperty("trial.during", "none");
                if (!during.equals("none") && !Boolean.getBoolean("trial.read")) {
                    stopWhileBusy(east, old, during);
                    return;
                }
                Bukkit.getPluginManager().disablePlugin(east);
                require(!east.isEnabled() && old.stopped().toCompletableFuture().isDone(), "stop");
                Bukkit.getAsyncScheduler().runNow(this, task -> {
                    expectClosed(() -> old.find(ID));
                    try {
                        require(own.find(ID).orElseThrow().amount() == 23, "peer");
                        getLogger().info("BOOK_RELEASED");
                    } catch (SQLException failure) {
                        throw new IllegalStateException(failure);
                    }
                });
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException(failure);
            }
        });
        return true;
    }

    private interface Request { void run() throws SQLException; }

    private static void expectClosed(Request job) {
        try { job.run(); }
        catch (IllegalStateException expected) { return; }
        catch (SQLException unexpected) { throw new IllegalStateException(unexpected); }
        throw new IllegalStateException("operation should have been refused");
    }

    private static void require(boolean ok, String name) {
        if (!ok) throw new IllegalStateException(name);
    }
}
