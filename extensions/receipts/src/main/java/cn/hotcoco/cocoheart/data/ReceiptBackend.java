package cn.hotcoco.cocoheart.data;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import java.util.UUID;

/** 只为同机的隔离试验提供接入。数据库记录为准，Redis 只持有短期提醒，不写入玩家资料或金额。 */
final class ReceiptBackend {
    private final String database;
    private final String user;
    private final int port;
    private final int reminders;

    ReceiptBackend(String database, String user, int port, int reminders) {
        if (database == null || !database.matches("[a-zA-Z0-9_]{1,64}") || user == null || user.isBlank()
                || port <= 0 || port > 65535 || reminders < 0 || reminders > 65535) {
            throw new IllegalArgumentException("Invalid local database settings");
        }
        this.database = database;
        this.user = user;
        this.port = port;
        this.reminders = reminders;
    }

    Connection connect() throws SQLException {
        String password = System.getenv("COCOHEART_RECEIPTS_MYSQL_PASSWORD");
        if (password == null || password.isBlank()) throw new SQLException("No test database password configured");
        var options = new Properties();
        options.setProperty("user", user);
        options.setProperty("password", password);
        options.setProperty("connectTimeout", "3000");
        options.setProperty("socketTimeout", "5000");
        String address = "jdbc:mysql://127.0.0.1:" + port + "/" + database;
        Connection db = new com.mysql.cj.jdbc.Driver().connect(address, options);
        if (db == null) throw new SQLException("MySQL driver unavailable");
        return db;
    }

    // 提醒可以过期或依据原回执重建。重复提醒不代表重复成交。
    boolean remind(String space, UUID request) throws IOException {
        if (reminders == 0) return false;
        String identity = database + "/" + space + "/" + request;
        String key = "cocoheart:receipt:" + UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", reminders), 800);
            socket.setSoTimeout(800);
            String command = "SET " + key + " 1 NX EX 600\r\n";
            socket.getOutputStream().write(command.getBytes(StandardCharsets.US_ASCII));
            var input = socket.getInputStream();
            String reply = new String(input.readNBytes(5), StandardCharsets.US_ASCII);
            if (reply.equals("+OK\r\n")) return true;
            if (reply.equals("$-1\r\n")) return false;
            throw new IOException("Redis did not confirm the reminder");
        }
    }
}
