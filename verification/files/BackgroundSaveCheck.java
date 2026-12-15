package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.storage.PlayerWrites;
import cn.hotcoco.cocoheart.storage.SaveFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class BackgroundSaveCheck {
    public static void main(String[] args) throws Exception {
        var blocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var job = PlayerWrites.submit(() -> {
            blocked.countDown();
            return release.await(5, TimeUnit.SECONDS);
        });
        try {
            require(blocked.await(3, TimeUnit.SECONDS));
            require(PlayerWrites.submit(() -> true).get(2, TimeUnit.SECONDS));
            require(!job.isDone());
        } finally {
            release.countDown();
        }
        require(job.get(3, TimeUnit.SECONDS));
        var dir = Files.createTempDirectory(Path.of("."), "player-files-");
        var original = Files.writeString(dir.resolve("inventory"), "initial");
        var backup = dir.resolve("backup");
        var save = PlayerWrites.submit(() -> {
            SaveFile.replaceKeepingBackup(original, backup, file -> Files.writeString(file, "current"));
            return true;
        });
        require(save.get(4, TimeUnit.SECONDS));
        require(Files.readString(backup).equals("initial") && Files.readString(original).equals("current"));
        var failed = PlayerWrites.submit(() -> { throw new java.io.IOException("fault"); });
        try {
            failed.join();
            throw new AssertionError("missing error");
        } catch (java.util.concurrent.CompletionException expected) {
            require(expected.getCause() instanceof java.io.IOException);
        }
        int[] expected = {2, 4, 8, 16, 32, 60, 60};
        for (int i = 0; i < expected.length; i++) {
            require(TimeUnit.NANOSECONDS.toSeconds(PlayerWrites.delay(i + 1, Integer.MIN_VALUE)) == expected[i]);
        }
        var entered = new CountDownLatch(3);
        var gate = new CountDownLatch(1);
        var writes = new java.util.ArrayList<java.util.concurrent.CompletableFuture<Boolean>>();
        try {
            for (int i = 0; i < 3; i++) {
                writes.add(PlayerWrites.submit(() -> {
                    entered.countDown();
                    return gate.await(8, TimeUnit.SECONDS);
                }));
            }
            require(entered.await(3, TimeUnit.SECONDS));
            for (int i = 0; i < 128; i++) writes.add(PlayerWrites.submit(() -> true));
            try {
                PlayerWrites.submit(() -> { throw new AssertionError("ran on caller"); });
                throw new AssertionError("backlog not bounded");
            } catch (java.util.concurrent.RejectedExecutionException full) {
                require(writes.size() == 131);
            }
        } finally {
            gate.countDown();
        }
        for (var write : writes) require(write.get(3, TimeUnit.SECONDS));
        System.out.println("QUEUE_FULL_OK busy=3 queued=128 rejected=1");
        System.out.println("BACKGROUND_SAVE_OK independent,backups,errors,backoff");
    }

    private static void require(boolean passed) {
        if (!passed) throw new AssertionError("player write scheduling");
    }
}
