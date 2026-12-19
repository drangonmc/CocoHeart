package cn.hotcoco.cocoheart.trade;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

/** 在新建的试验账本中，单独结束子进程，核对两份版本在提交前后的去向。 */
public final class LedgerInterruptCheck {
    private static final UUID BOOK = new UUID(0, 801);
    private static final UUID SELLER = new UUID(0, 802);

    public static void main(String[] args) throws Exception {
        if (args.length == 1) {
            Path file = Path.of("isolated.sqlite").toAbsolutePath();
            if (!Files.isRegularFile(Path.of("interruption.trial"))) throw new AssertionError("expected fixture");
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
                 var sql = db.createStatement()) {
                sql.execute("PRAGMA synchronous=FULL");
                LedgerCheckpoint.attach(db, LedgerCheckpoint.file(file));
                sql.execute("BEGIN IMMEDIATE");
                LedgerCheckpoint.verify(db);
                if (sql.executeUpdate("UPDATE account SET balance=11250 WHERE balance=10000") != 1) throw new AssertionError();
                LedgerCheckpoint.changed(db);
                if (args[0].equals("after")) sql.execute("COMMIT");
                Runtime.getRuntime().halt(27);
            }
            throw new AssertionError();
        }
        Path home = Files.createTempDirectory(Path.of(".").toAbsolutePath(), "ledger-interrupt-").normalize();
        Path file = home.resolve("isolated.sqlite");
        Files.createFile(home.resolve("interruption.trial"));
        try (var book = TradeBook.create(file, BOOK)) {
            book.addAccount(SELLER, 10000);
        }
        for (String phase : new String[] {"before", "after"}) {
            var executable = Path.of(System.getProperty("java.home"), "bin", "java");
            var process = new ProcessBuilder(executable.toString(), "--enable-native-access=ALL-UNNAMED",
                    "-cp", System.getProperty("java.class.path"), LedgerInterruptCheck.class.getName(), phase)
                    .directory(home.toFile()).inheritIO().start();
            try {
                if (!process.waitFor(12, java.util.concurrent.TimeUnit.SECONDS) || process.exitValue() != 27) {
                    throw new AssertionError("child did not stop at " + phase);
                }
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
            try (var book = TradeBook.open(file, BOOK)) {
                if (book.balance(SELLER) != (phase.equals("before") ? 10000 : 11250)) throw new AssertionError(phase);
            }
        }

        // 还原到上一版的结构，验证首次升级。已有空凭据时，不能静默采信这个旧库。
        var proof = LedgerCheckpoint.file(file);
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + file);
             var sql = db.createStatement()) {
            sql.execute("DROP TABLE last_deposit");
            sql.execute("DROP TABLE ledger_checkpoint");
        }
        Files.move(proof, home.resolve("held-proof"));
        Files.createFile(proof);
        try (var ignored = TradeBook.open(file, BOOK)) {
            throw new AssertionError("existing empty checkpoint overwritten");
        } catch (SQLException expected) {
            if (Files.size(proof) != 0 || !expected.getMessage().contains("checkpoint")) throw expected;
        }
        Files.move(proof, home.resolve("empty-proof"));
        try (var book = TradeBook.open(file, BOOK)) {
            if (book.balance(SELLER) != 11250 || !Files.isRegularFile(proof)) throw new AssertionError("upgrade");
        }
        System.out.println("LEDGER_INTERRUPT_OK before=10000 after=11250 empty=blocked upgrade=11250");
    }
}
