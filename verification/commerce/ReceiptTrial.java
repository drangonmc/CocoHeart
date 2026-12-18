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
            expectClosed(() -> own.find(ID));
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
        });
    }

    @Override
    public void onDisable() {
        if (own != null) {
            expectClosed(() -> service.open(Space.PRIVATE));
            getLogger().info("BOOK_NO_REOPEN " + getName());
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender() || !getName().equals("WestShelf")) return false;
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            try {
                var east = Bukkit.getPluginManager().getPlugin("EastShelf");
                Book old = (Book) east.getClass().getMethod("privateBook").invoke(east);
                require(!old.stopped().toCompletableFuture().isDone(), "stopped early");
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
