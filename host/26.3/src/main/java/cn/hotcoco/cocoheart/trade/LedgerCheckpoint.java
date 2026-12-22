package cn.hotcoco.cocoheart.trade;

import cn.hotcoco.cocoheart.storage.SaveFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;

/** 两份文件各保留同一个版本号。只还原其中一份时，拒绝继续扣钱、上架或发货。 */
final class LedgerCheckpoint {
    private LedgerCheckpoint() {}

    static Path file(Path ledger) {
        return ledger.resolveSibling(ledger.getFileName() + ".checkpoint");
    }

    static void activate(Connection db, Path ledger) throws SQLException {
        boolean registered;
        try (var sql = db.createStatement();
             var rows = sql.executeQuery("SELECT 1 FROM main.sqlite_master WHERE type='table' AND name='ledger_checkpoint'")) {
            registered = rows.next();
        }
        var proof = file(ledger);
        if (registered) {
            attach(db, proof);
            verify(db);
            return;
        }

        try (var sql = db.createStatement()) {
            // 只在首次升级前取得独占锁。否则已有读事务也可能让 COMMIT 才失败，留下空凭据。
            sql.execute("BEGIN EXCLUSIVE");
            try {
                try {
                    Files.createFile(proof);
                    SaveFile.confirmDirectory(proof.getParent());
                } catch (IOException refused) {
                    throw new SQLException("Cannot initialize trade checkpoint. Keep both files and review the backup.", refused);
                }
                attachFile(db, proof);
                // SQLite 禁止在事务中改变同步等级。新附加的库必须已经达到 FULL 或更高。
                try (var mode = sql.executeQuery("PRAGMA proof.synchronous")) {
                    if (!mode.next() || mode.getInt(1) < 2) throw new SQLException("Trade checkpoint requires FULL synchronous");
                }
                sql.execute("CREATE TABLE main.ledger_checkpoint (slot INTEGER PRIMARY KEY CHECK(slot=1), revision TEXT NOT NULL) STRICT");
                sql.execute("CREATE TABLE main.last_deposit (seller TEXT PRIMARY KEY REFERENCES account(id), offer TEXT NOT NULL REFERENCES offer(id)) STRICT");
                sql.execute("CREATE TABLE proof.ledger_checkpoint (slot INTEGER PRIMARY KEY CHECK(slot=1), revision TEXT NOT NULL) STRICT");
                sql.execute("INSERT INTO main.ledger_checkpoint VALUES(1, lower(hex(randomblob(16))))");
                sql.execute("INSERT INTO proof.ledger_checkpoint SELECT * FROM main.ledger_checkpoint");
                sql.execute("COMMIT");
            } catch (SQLException | RuntimeException | Error failure) {
                try { sql.execute("ROLLBACK"); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                throw failure;
            }
        }
        verify(db);
    }

    private static void attachFile(Connection db, Path proof) throws SQLException {
        if (!Files.isRegularFile(proof, LinkOption.NOFOLLOW_LINKS)) throw new SQLException("Missing trade checkpoint");
        try (var attach = db.prepareStatement("ATTACH DATABASE ? AS proof")) {
            attach.setString(1, proof.toUri().toASCIIString() + "?mode=rw");
            attach.execute();
        }
        // 跨文件提交依赖 SQLite 自带的回滚日志。遇到其他模式不能擅自改库或拆成两次提交。
        checkMode(db, "main");
        checkMode(db, "proof");
    }

    static void attach(Connection db, Path proof) throws SQLException {
        attachFile(db, proof);
        try (var sql = db.createStatement()) {
            sql.execute("PRAGMA proof.synchronous=FULL");
        }
    }

    static void checkMode(Connection db, String schema) throws SQLException {
        try (var sql = db.createStatement(); var mode = sql.executeQuery("PRAGMA " + schema + ".journal_mode")) {
            if (!mode.next() || !"delete".equalsIgnoreCase(mode.getString(1))) {
                throw new SQLException("Trade checkpoint requires DELETE journal mode");
            }
        }
    }

    static void verify(Connection db) throws SQLException {
        try (var sql = db.createStatement(); var rows = sql.executeQuery("""
                SELECT 1 FROM main.ledger_checkpoint a JOIN proof.ledger_checkpoint b USING(slot, revision)
                WHERE a.slot=1 AND length(a.revision)=32
                """)) {
            if (!rows.next()) throw new SQLException("Trade checkpoint mismatch. Restore the matching pair.");
        }
    }

    static void changed(Connection db) throws SQLException {
        // 每笔操作使用独立连接。同单重试等没有实际变更的操作保留原版本。
        try (var sql = db.createStatement(); var changes = sql.executeQuery("SELECT total_changes()")) {
            if (changes.next() && changes.getLong(1) == 0) return;
        }
        try (var sql = db.createStatement()) {
            if (sql.executeUpdate("UPDATE main.ledger_checkpoint SET revision=lower(hex(randomblob(16))) WHERE slot=1") != 1
                    || sql.executeUpdate("UPDATE proof.ledger_checkpoint SET revision=(SELECT revision FROM main.ledger_checkpoint WHERE slot=1) WHERE slot=1") != 1) {
                throw new SQLException("Trade checkpoint update failed");
            }
        }
    }
}
