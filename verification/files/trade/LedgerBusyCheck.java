package cn.hotcoco.cocoheart.trade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

/** 旧库首次启用配对时，另一个读或写事务尚未退出。不能凭空留下无法区分来源的零字节凭据。 */
public final class LedgerBusyCheck {
    public static void main(String[] args) throws Exception {
        check(false);
        check(true);
        System.out.println("LEDGER_BUSY_OK reader=true writer=true preserved=true reopen=2");
    }

    private static void check(boolean writer) throws Exception {
        Path dir = Files.createTempDirectory(Path.of("."), "busy-").toAbsolutePath();
        Path file = dir.resolve("中文 #1.sqlite");
        Path proof = LedgerCheckpoint.file(file);
        UUID id = UUID.randomUUID(), owner = UUID.randomUUID();
        try (var book = TradeBook.create(file, id)) {
            book.addAccount(owner, 1275);
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
             var sql = db.createStatement()) {
            sql.executeUpdate("DROP TABLE last_deposit");
            sql.executeUpdate("DROP TABLE ledger_checkpoint");
            Files.move(proof, dir.resolve("original-proof"));
            byte[] source = Files.readAllBytes(file);
            sql.execute(writer ? "BEGIN IMMEDIATE" : "BEGIN");
            try (var rows = sql.executeQuery("SELECT balance FROM account")) {
                if (!rows.next() || rows.getInt(1) != 1275) throw new AssertionError("fixture");
            }
            try (var ignored = TradeBook.open(file, id)) {
                throw new AssertionError("upgrade passed through another transaction");
            } catch (SQLException busy) {
                if (!busy.getMessage().contains("SQLITE_BUSY")) throw busy;
            } finally {
                sql.execute("ROLLBACK");
            }
            if (!Files.notExists(proof) || !java.util.Arrays.equals(source, Files.readAllBytes(file))) {
                throw new AssertionError("rejected upgrade left a checkpoint or changed ledger");
            }
        }
        for (int i = 0; i < 2; ++i) {
            try (var book = TradeBook.open(file, id)) {
                if (book.balance(owner) != 1275 || Files.size(proof) == 0) throw new AssertionError("cannot reopen");
            }
        }
    }
}
