package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.util.Util;
import net.minecraft.world.level.saveddata.maps.MapIndex;
import net.minecraft.world.level.storage.SavedDataStorage;

/** 在进程私有的临时目录里，实际调用游戏的地图编号存档和普通存档两条路径。 */
public final class WorldSaveCheck {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Path root = Files.createTempDirectory(Path.of("."), "save-check-");
        boolean passed = true;
        try {
            for (boolean maps : new boolean[]{false, true}) {
                passed &= waitForOutstandingWrites(root.resolve("barrier-" + maps), maps);
                passed &= writeFailure(root.resolve("failure-" + maps), maps);
            }
        } finally {
            Util.DIMENSION_DATA_IO_POOL.shutdownAndAwait(10, TimeUnit.SECONDS);
        }
        if (!passed) {
            throw new AssertionError("World save completed early or dropped a failed write");
        }
        System.out.println("WORLD_SAVE_OK barriers=2 faults=2");
    }

    private static SavedDataStorage store(Path dir) {
        return new SavedDataStorage(dir, null, HolderLookup.Provider.create(Stream.empty()));
    }

    private static CompletableFuture<?> save(SavedDataStorage storage, boolean maps) {
        return maps ? storage.saveMaps() : storage.scheduleSave();
    }

    private static Path file(Path dir) {
        return MapIndex.TYPE.id().withSuffix(".dat").resolveAgainst(dir);
    }

    private static int read(Path dir) throws Exception {
        var tag = NbtIo.readCompressed(file(dir), NbtAccounter.unlimitedHeap());
        return tag.getCompoundOrEmpty("data").getIntOr("map", -1);
    }

    private static boolean waitForOutstandingWrites(Path dir, boolean maps) throws Exception {
        var storage = store(dir);
        var index = new MapIndex(12);
        storage.set(MapIndex.TYPE, index);
        // 让四个实际写盘线程都在同一处等待，不依赖磁盘碰巧足够慢。
        var paused = new CountDownLatch(4);
        var resume = new CountDownLatch(1);
        boolean waited;
        CompletableFuture<?> tail;
        try {
            for (int i = 0; i < 4; i++) {
                Util.DIMENSION_DATA_IO_POOL.execute(() -> {
                    paused.countDown();
                    try {
                        if (!resume.await(12, TimeUnit.SECONDS)) {
                            throw new AssertionError("test timeout");
                        }
                    } catch (InterruptedException e) {
                        throw new AssertionError(e);
                    }
                });
            }
            if (!paused.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("storage workers never paused");
            }
            var first = save(storage, maps);
            if (first.isDone() || index.isDirty() || Files.exists(file(dir))) {
                throw new AssertionError("missing pending write");
            }
            waited = !save(storage, maps).isDone() && !storage.scheduleSave().isDone();
            index.getNextMapId();
            tail = storage.scheduleSave();
        } finally {
            resume.countDown();
        }
        storage.close();
        boolean joined = tail.isDone();
        tail.join();
        int result = read(dir);
        System.out.printf("barrier maps=%s waited=%s joined=%s final=%d%n", maps, waited, joined, result);
        return waited && joined && result == 13;
    }

    private static boolean writeFailure(Path dir, boolean maps) throws Exception {
        var storage = store(dir);
        var index = new MapIndex(28);
        storage.set(MapIndex.TYPE, index);
        // 在目标位置造一个非空目录，普通权限和管理员下都不能替换。
        var blocked = Files.createDirectories(file(dir));
        Path marker = Files.createFile(blocked.resolve("keep"));
        boolean rejected = false;
        try {
            save(storage, maps).join();
        } catch (CompletionException expected) {
            rejected = true;
        }
        boolean retained = index.isDirty() && Files.exists(marker);
        try (var paths = Files.list(blocked.getParent())) {
            retained &= paths.noneMatch(p -> p.getFileName().toString().endsWith(".tmp"));
        }
        Files.delete(marker);
        Files.delete(blocked);
        storage.saveAndJoin();
        int result = Files.exists(file(dir)) ? read(dir) : -1;
        System.out.printf("fault maps=%s rejected=%s retained=%s retried=%d%n", maps, rejected, retained, result);
        storage.close();
        return rejected && retained && result == 28 && !index.isDirty();
    }
}
