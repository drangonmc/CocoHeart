package cn.hotcoco.cocoheart.items;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;

/** 真实写入同一份恢复文件。旧版也能跑这份测试，按完整重写或原样追加分别计数。 */
public final class JournalWriteCheck {
    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        var dir = Files.createTempDirectory(Path.of("."), "journal-");
        var source = new LevelStorageSource(dir, dir.resolve("backups"), null, null);
        try (var storage = source.createAccess("trial")) {
            var transfers = new ItemHandoffs(storage);
            var field = ItemHandoffs.class.getDeclaredField("groups");
            field.setAccessible(true);
            var book = (SaveGroups<CompoundTag>) field.get(transfers);
            var file = storage.getLevelPath(LevelResource.ROOT).resolve("cocoheart-items.dat");
            byte[] previous = {};
            long total = 0;
            int rewrites = 0;
            for (int i = 0; i < 100; ++i) {
                book.record(Map.of("left" + i, sample(i), "right" + i, sample(100 + i)));
                book.prepare("left" + i);
                byte[] now = Files.readAllBytes(file);
                if (previous.length == 0 || now.length < previous.length
                        || !Arrays.equals(previous, 0, previous.length, now, 0, previous.length)) {
                    total += now.length;
                    ++rewrites;
                } else total += now.length - previous.length;
                previous = now;
            }
            System.out.println("JOURNAL_BUDGET groups=100 live=200 rewrites=" + rewrites + " bytes=" + total);
            if (rewrites != 1 || total != previous.length) throw new AssertionError("repacked unrelated groups");
        }
    }

    private static CompoundTag sample(int id) {
        var data = new CompoundTag();
        byte[] bytes = new byte[1024];
        new Random(2509L + id).nextBytes(bytes);
        data.putByteArray("fixture", bytes);
        return data;
    }
}
