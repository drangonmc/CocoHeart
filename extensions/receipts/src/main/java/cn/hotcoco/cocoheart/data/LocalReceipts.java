package cn.hotcoco.cocoheart.data;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/** 本地试验提供者。每次操作独立取得、归还连接，插件无法指定路径或任意执行 SQL。 */
public final class LocalReceipts extends JavaPlugin implements ReceiptService, Listener {
    private static final StackWalker CALLER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private final Map<Plugin, EnumMap<Space, Session>> books = new IdentityHashMap<>();
    // 停用事件早于 isEnabled() 变为 false。关掉窗口期内的重新申请，不持有旧插件。
    private final Set<Plugin> stopping = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private Set<String> shared = Set.of();
    private Path file;
    private ReceiptBackend remote;
    private boolean accepting;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        shared = Set.copyOf(getConfig().getStringList("shared"));
        String backend = getConfig().getString("backend", "sqlite");
        if ("mysql-loopback".equals(backend)) {
            remote = new ReceiptBackend(getConfig().getString("mysql.database"), getConfig().getString("mysql.user"),
                    getConfig().getInt("mysql.port"), getConfig().getInt("mysql.reminder-port"));
            if (System.getenv("COCOHEART_RECEIPTS_MYSQL_PASSWORD") == null) {
                throw new IllegalStateException("MySQL 试验模式未设置密码，不会回退到本地空库");
            }
            getLogger().info("MySQL 同机试验模式。连接及表结构由第一次后台读写验证。");
        } else if ("sqlite".equals(backend)) {
            remote = null;
            if (!openLocal()) return;
        } else {
            throw new IllegalArgumentException("未知的回执存储方式，未注册服务");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        synchronized (books) { accepting = true; }
        Bukkit.getServicesManager().register(ReceiptService.class, this, this, ServicePriority.Normal);
    }

    private boolean openLocal() {
        file = getDataFolder().toPath().resolve("receipts.sqlite").toAbsolutePath().normalize();
        // 安装者明确开新库。已有目录缺库时绝不自动重建，防止把旧记录当作没有。
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            getLogger().severe("没有可用的试验账本，请先核对备份和初始化步骤。不会自动新建。");
            Bukkit.getPluginManager().disablePlugin(this);
            return false;
        }
        try {
            verifyLocal(file);
        } catch (SQLException | java.io.IOException invalid) {
            getLogger().severe("试验账本未初始化、格式错误或不可读，已停止注册。请保留原文件。" + invalid.getMessage());
            Bukkit.getPluginManager().disablePlugin(this);
            return false;
        }
        return true;
    }

    private static void verifyLocal(Path file) throws SQLException, java.io.IOException {
        if (Files.size(file) == 0) throw new SQLException("empty file");
        try (var db = new org.sqlite.JDBC().connect("jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=ro", new Properties());
             var query = db.createStatement();
             var rows = query.executeQuery("PRAGMA table_info(cocoheart_receipts)")) {
            var columns = new java.util.ArrayList<String>();
            while (rows.next()) columns.add(rows.getString("name") + "/" + rows.getString("type") + "/"
                    + rows.getInt("notnull") + "/" + rows.getInt("pk"));
            if (!columns.equals(java.util.List.of("space_id/VARBINARY(128)/1/1", "request_id/CHAR(36)/1/2",
                    "actor/CHAR(36)/1/0", "amount/BIGINT/1/0"))) throw new SQLException("unexpected receipt schema");
        }
    }

    @Override
    public Book open(Space space) {
        JavaPlugin caller = JavaPlugin.getProvidingPlugin(CALLER.getCallerClass());
        String name = caller.getName();
        if (Bukkit.getPluginManager().getPlugin(name) != caller) throw new IllegalStateException("Unknown plugin");
        synchronized (books) {
            if (!accepting || !caller.isEnabled() || stopping.contains(caller)) {
                throw new IllegalStateException("Inactive receipt consumer");
            }
            if (space == Space.SHARED && !shared.contains(name)) throw new IllegalStateException("Shared access not configured");
            String key = space == Space.SHARED ? "shared" : "private/" + name;
            return books.computeIfAbsent(caller, p -> new EnumMap<>(Space.class))
                    .computeIfAbsent(space, s -> new Session(file, key, remote));
        }
    }

    @EventHandler
    public void enabled(org.bukkit.event.server.PluginEnableEvent event) {
        synchronized (books) { stopping.remove(event.getPlugin()); }
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    public void disabled(PluginDisableEvent event) {
        Map<Space, Session> previous;
        synchronized (books) {
            stopping.add(event.getPlugin());
            previous = books.remove(event.getPlugin());
        }
        if (previous != null) previous.values().forEach(Session::stop);
    }

    @Override
    public void onDisable() {
        Map<Plugin, EnumMap<Space, Session>> previous;
        synchronized (books) {
            accepting = false;
            previous = new IdentityHashMap<>(books);
            books.clear();
        }
        previous.values().forEach(sessions -> sessions.values().forEach(Session::stop));
    }

    private static final class Session implements Book {
        private final Path file;
        private final String space;
        private final ReceiptBackend remote;
        private final CompletableFuture<Void> drained = new CompletableFuture<>();
        private boolean closed;
        private int active;

        Session(Path file, String space, ReceiptBackend remote) {
            this.remote = remote;
            this.file = file;
            this.space = space;
        }

        @Override
        public CompletionStage<Void> stopped() { return drained.minimalCompletionStage(); }

        void stop() {
            boolean done;
            synchronized (this) {
                closed = true;
                done = active == 0;
            }
            if (done) drained.complete(null);
        }

        private synchronized void enter() {
            if (closed || Bukkit.isPrimaryThread() || Bukkit.isGlobalTickThread()) {
                throw new IllegalStateException("Receipt session closed or called on a game thread");
            }
            active++;
        }

        private void leave() {
            boolean done;
            synchronized (this) {
                active--;
                done = closed && active == 0;
            }
            if (done) drained.complete(null);
        }

        private Connection connect() throws SQLException {
            if (remote != null) return remote.connect();
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new SQLException("Receipt file is unavailable");
            var settings = new Properties();
            settings.setProperty("busy_timeout", "1200");
            return new org.sqlite.JDBC().connect("jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=rw", settings);
        }

        @Override
        public Result record(UUID id, Receipt value) throws SQLException {
            enter();
            try {
                Result result;
                try (Connection db = connect()) {
                    result = ReceiptTable.record(db, space, Objects.requireNonNull(id), Objects.requireNonNull(value));
                }
                if (remote != null && result != Result.CONFLICT) {
                    try {
                        remote.remind(space, id);
                    } catch (java.io.IOException unavailable) {
                        System.getLogger(LocalReceipts.class.getName()).log(System.Logger.Level.WARNING,
                                "CocoHeart: receipt confirmed but Redis reminder unavailable for " + id);
                    }
                }
                return result;
            } finally {
                leave();
            }
        }

        @Override
        public Optional<Receipt> find(UUID id) throws SQLException {
            enter();
            try (Connection db = connect()) {
                return ReceiptTable.find(db, space, Objects.requireNonNull(id));
            } finally {
                leave();
            }
        }
    }
}
