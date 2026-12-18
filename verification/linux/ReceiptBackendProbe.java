package cn.hotcoco.cocoheart.data;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** 仅在临时 Linux 任务中使用。和本地插件共用回执读写代码，不启动游戏服。 */
public final class ReceiptBackendProbe {
    public static void main(String[] args) throws Exception {
        var backend = new ReceiptBackend("trial", "receipt_trial", Integer.parseInt(args[0]), Integer.parseInt(args[2]));
        if (args[1].equals("down")) {
            try (var ignored = backend.connect()) { throw new AssertionError("unexpected server"); }
            catch (SQLException expected) {
                if (!expected.getSQLState().startsWith("08")) throw expected;
                System.out.println("JDBC_OFFLINE_REPORTED");
            }
            return;
        }
        boolean first = args[1].equals("race");
        var request = new UUID(11, 1);
        var fact = new ReceiptService.Receipt(new UUID(22, 2), 51);
        if (args[1].equals("notify")) {
            try (var db = backend.connect()) {
                if (!ReceiptTable.find(db, "shared", request).orElseThrow().equals(fact)) throw new AssertionError("source");
            }
            if (!backend.remind("shared", request) || backend.remind("shared", request)) throw new AssertionError("duplicate");
            System.out.println("REDIS_MARKER_OK duplicate=0");
            return;
        }
        if (first) {
            try { backend.remind("shared", request); throw new AssertionError("unexpected Redis"); }
            catch (java.io.IOException expected) { System.out.println("REDIS_OFFLINE_REPORTED"); }
        }
        var jobs = Executors.newFixedThreadPool(8);
        try {
            var gate = new CountDownLatch(1);
            var futures = new ArrayList<Future<ReceiptService.Result>>();
            for (int i = 0; i < 8; ++i) {
                futures.add(jobs.submit(() -> {
                    gate.await();
                    try (var db = backend.connect()) {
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
        try (var db = backend.connect()) {
            if (ReceiptTable.record(db, "shared", request, new ReceiptService.Receipt(fact.actor(), 88))
                    != ReceiptService.Result.CONFLICT || !ReceiptTable.find(db, "shared", request).orElseThrow().equals(fact)
                    || ReceiptTable.find(db, "private/EastShelf", request).isPresent()) {
                throw new AssertionError("scope or identity");
            }
        }
        System.out.println(first ? "JDBC_RACE_OK clients=8 added=1" : "JDBC_RESTART_OK clients=8 added=0");
    }
}
