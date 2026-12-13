package cn.hotcoco.cocoheart.verify;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;

/** 仅在临时存档中模拟写入器拒绝一份数据，不生成庞大的区块。 */
public final class ChunkFileCheck {
    private static CompoundTag refused(AtomicBoolean reached) {
        var sample = new CompoundTag(new HashMap<String, Tag>() {
            @Override
            public Set<Map.Entry<String, Tag>> entrySet() {
                reached.set(true);
                throw new RegionFileStorage.RegionFileSizeException("simulated storage refusal");
            }
        });
        // 空数据不会经过逐项写入，必须确认模拟的拒绝确实发生。
        sample.putInt("marker", 49);
        return sample;
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        boolean passed = true;
        for (boolean staged : new boolean[] {false, true}) {
            Path dir = Files.createTempDirectory(Path.of("."), "chunk-file-");
            var info = new RegionStorageInfo("trial", null, "cocoheart_test");
            var pos = new ChunkPos(-12, 3);
            var old = new CompoundTag();
            old.putInt("marker", 23);
            try (var storage = new RegionFileStorage(info, dir, false)) {
                storage.write(pos, old);
                storage.flush();
            }
            boolean rejected = false;
            var reached = new AtomicBoolean();
            try (var storage = new RegionFileStorage(info, dir, false)) {
                if (!old.equals(storage.read(pos))) {
                    throw new AssertionError("invalid initial record");
                }
                try {
                    if (staged) {
                        var write = storage.moonrise$startWrite(pos.x(), pos.z(), refused(reached));
                        storage.moonrise$finishWrite(pos.x(), pos.z(), write);
                    } else {
                        storage.write(pos, refused(reached));
                    }
                } catch (IOException failure) {
                    if (!(failure.getCause() instanceof RegionFileStorage.RegionFileSizeException)) {
                        throw failure;
                    }
                    rejected = true;
                }
            }
            if (!reached.get()) {
                throw new AssertionError("test did not reach the rejection path");
            }
            try (var storage = new RegionFileStorage(info, dir, false)) {
                var read = storage.read(pos);
                boolean retained = old.equals(read);
                System.out.printf("chunk staged=%s refused=true rejected=%s retained=%s missing=%s%n",
                        staged, rejected, retained, read == null);
                passed &= rejected && retained;
                storage.write(pos, old);
                if (staged) {
                    var remove = storage.moonrise$startWrite(pos.x(), pos.z(), null);
                    storage.moonrise$finishWrite(pos.x(), pos.z(), remove);
                } else {
                    storage.write(pos, null);
                }
                if (storage.read(pos) != null) {
                    throw new AssertionError("intentional deletion failed");
                }
            }
        }
        if (!passed) {
            throw new AssertionError("rejected data cleared last saved record");
        }
    }
}
