package cn.hotcoco.cocoheart.items;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;

public final class JournalReplayCheck {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        var root = Files.createTempDirectory(Path.of("."), "replay-");
        var source = new LevelStorageSource(root, root.resolve("backups"), null, null);
        try (var storage = source.createAccess("trial")) {
            var path = storage.getLevelPath(LevelResource.ROOT).resolve("cocoheart-items.dat");
            var journal = new ItemRecovery(storage).journal();
            var initial = new SaveGroups.Image<>("initial", new CompoundTag());
            var after = new SaveGroups.Image<>("updated", new CompoundTag());
            var one = Map.of("a", initial, "b", initial);
            var next = Map.of("a", after);
            journal.publishChanges(one, one, Set.of());
            int boundary = (int) Files.size(path);
            journal.publishChanges(next, next, Set.of("a", "b"));
            byte[] contents = Files.readAllBytes(path);
            for (int cut : new int[]{boundary, boundary + 5, boundary + 16, contents.length - 1}) {
                Files.write(path, Arrays.copyOf(contents, cut));
                require(ItemJournal.read(path).getListOrEmpty("Records").size() == 2);
            }
            Files.write(path, Arrays.copyOf(contents, contents.length + 64));
            require(ItemJournal.read(path).getListOrEmpty("Records").size() == 1);
            Files.write(path, new byte[]{1}, java.nio.file.StandardOpenOption.APPEND);
            try {
                ItemJournal.read(path);
                throw new AssertionError("nonzero journal tail accepted");
            } catch (IOException expected) {
                require(expected.getMessage().contains("Non-zero"));
            }
            Files.write(path, contents);
            var records = ItemJournal.read(path).getListOrEmpty("Records");
            require(records.size() == 1 && "updated".equals(records.getCompound(0).orElseThrow().getStringOr("Version", "")));
            contents[contents.length - 1] ^= 1;
            Files.write(path, contents);
            try {
                ItemJournal.read(path);
                throw new AssertionError("corrupt record accepted");
            } catch (IOException expected) {
                require(expected.getMessage().contains("checksum"));
            }
            journal.publish(Map.of());
            for (int i = 0; i < 260; ++i) {
                var current = Map.of("a", new SaveGroups.Image<>(Integer.toString(i), new CompoundTag()));
                journal.publishChanges(current, current, Set.of());
            }
            require("259".equals(ItemJournal.read(path).getListOrEmpty("Records").getCompound(0)
                    .orElseThrow().getStringOr("Version", "")));
        }
        System.out.println("JOURNAL_REPLAY_OK cuts=4 zeroTail=1 badTail=1 checksum=1 compact=1");
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("inventory journal mismatch");
    }
}
