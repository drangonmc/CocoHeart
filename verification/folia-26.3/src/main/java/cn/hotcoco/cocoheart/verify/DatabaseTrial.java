package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.sql.DriverManager;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/** 只核实服务器已经附带的驱动。禁止从外部读取配置或打开网络数据库连接。 */
public final class DatabaseTrial extends JavaPlugin {
    @Override
    public void onEnable() {
        if (!"127.0.0.1".equals(Bukkit.getIp())
                || !Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_database")) {
            throw new IllegalStateException("isolated test only");
        }
        Bukkit.getAsyncScheduler().runNow(this, task -> {
            try {
                var folder = Files.createDirectories(getDataFolder().toPath());
                var file = Files.createTempFile(folder, "example-", ".sqlite");
                Class.forName("org.sqlite.JDBC");
                String url = "jdbc:sqlite:" + file.toAbsolutePath();
                try (var db = DriverManager.getConnection(url); var query = db.createStatement()) {
                    query.executeUpdate("CREATE TABLE items (id INTEGER PRIMARY KEY, amount INTEGER NOT NULL)");
                    query.executeUpdate("INSERT INTO items VALUES (1, 17)");
                    db.setAutoCommit(false);
                    query.executeUpdate("UPDATE items SET amount = 0 WHERE id = 1");
                    db.rollback();
                }
                try (var db = DriverManager.getConnection(url); var query = db.createStatement();
                     var rows = query.executeQuery("SELECT id, amount FROM items")) {
                    if (!rows.next() || rows.getInt(1) != 1 || rows.getInt(2) != 17 || rows.next()) {
                        throw new IllegalStateException("SQLite rollback or reopen");
                    }
                }
                Class.forName("com.mysql.cj.jdbc.Driver");
                String sample = "jdbc:mysql://localhost/example";
                if (!DriverManager.getDriver(sample).acceptsURL(sample)) {
                    throw new IllegalStateException("MySQL driver lookup");
                }
                getLogger().info("WORLD_TRIAL_DONE database PASS sqliteReopen=17 mysqlDriver=true mysqlConnected=false redisTested=false");
            } catch (ReflectiveOperationException | java.io.IOException | java.sql.SQLException failure) {
                throw new IllegalStateException("driver check", failure);
            }
        });
    }
}
