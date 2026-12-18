package cn.hotcoco.cocoheart.data;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** 仅在临时 Linux 任务中使用。和本地插件共用回执读写代码，不启动游戏服。 */
public final class ReceiptBackendProbe {
    private static Connection connect(int port) throws SQLException {
        var options = new Properties();
        options.setProperty("user", "receipt_trial");
        options.setProperty("password", System.getenv("TRIAL_ONLY_PASSWORD"));
        options.setProperty("connectTimeout", "3000");
        options.setProperty("socketTimeout", "5000");
        return DriverManager.getConnection("jdbc:mysql://127.0.0.1:" + port + "/trial", options);
    }

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        if (args[1].equals("down")) {
            try (var ignored = connect(port)) { throw new AssertionError("unexpected server"); }
            catch (SQLException expected) {
                if (!expected.getSQLState().startsWith("08")) throw expected;
                System.out.println("JDBC_OFFLINE_REPORTED");
            }
            return;
        }
        boolean first = args[1].equals("race");
        var request = new UUID(11, 1);
        var fact = new ReceiptService.Receipt(new UUID(22, 2), 51);
        var jobs = Executors.newFixedThreadPool(8);
        try {
            var gate = new CountDownLatch(1);
            var futures = new ArrayList<Future<ReceiptService.Result>>();
            for (int i = 0; i < 8; ++i) {
                futures.add(jobs.submit(() -> {
                    gate.await();
                    try (var db = connect(port)) {
                        return ReceiptTable.record(db, "shared", request, fact);
                    }
                }));
            }
            gate.countDown();
            int created = 0;
            for (var job : futures) {
                switch (job.get()) {
                    case ADDED -> ++created;
                    case REPEATED -> {}
                    case CONFLICT -> throw new AssertionError("replay conflict");
                }
            }
            if (created != (first ? 1 : 0)) throw new AssertionError("written " + created);
        } finally {
            jobs.shutdownNow();
        }
        try (var db = connect(port)) {
            if (ReceiptTable.record(db, "shared", request, new ReceiptService.Receipt(fact.actor(), 88))
                    != ReceiptService.Result.CONFLICT || !ReceiptTable.find(db, "shared", request).orElseThrow().equals(fact)
                    || ReceiptTable.find(db, "private/EastShelf", request).isPresent()) {
                throw new AssertionError("scope or identity");
            }
        }
        System.out.println(first ? "JDBC_RACE_OK clients=8 added=1" : "JDBC_RESTART_OK clients=8 added=0");
    }
}
