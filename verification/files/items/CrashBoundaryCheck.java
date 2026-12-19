package cn.hotcoco.cocoheart.items;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.TagValueInput;

/** 真实 NBT 与世界目录。每个故障都在新建副本里精确停在一个文件边界。 */
public final class CrashBoundaryCheck {
    private static final UUID A = UUID.randomUUID(), B = UUID.randomUUID();
    private static final String PROOF = "cocoheart-trade-checks";

    private static CompoundTag player(UUID id, String stamp, String order, String handoff) {
        var result = new CompoundTag();
        result.store("UUID", UUIDUtil.CODEC, id);
        result.putString("Player", id.toString());
        result.putString(ItemHandoffs.STAMP, stamp);
        var trade = new CompoundTag();
        trade.putString("order", order);
        if (handoff != null) trade.putString("handoff", handoff);
        result.put(TradeState.KEY, trade);
        return result;
    }

    private static net.minecraft.world.level.storage.ValueInput input(CompoundTag data) {
        var registry = HolderLookup.Provider.create(java.util.stream.Stream.empty());
        return TagValueInput.create(ProblemReporter.DISCARDING, registry, data);
    }

    private static boolean join(Path dir, UUID id, CompoundTag data) {
        return TradeGuard.mayJoin(dir, id, Optional.of(input(data)));
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Path dir = Files.createTempDirectory(Path.of("."), "checkpoint-test-");
        var source = new LevelStorageSource(dir, dir.resolve("backups"), null, null);
        try (var storage = source.createAccess("fixture")) {
            var players = Files.createDirectories(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            var home = storage.getLevelPath(LevelResource.ROOT);
            var book = new ItemRecovery(storage);
            var a = players.resolve(A + ".dat");
            var b = players.resolve(B + ".dat");
            var old = player(A, "old", "one", null);
            old.put(TradeState.KEY, TradeGuard.loaded(input(old)));
            NbtIo.writeCompressed(old, a);
            book.recover();
            boolean legacy = join(players, A, old);
            var before = player(A, "before", "one", "a");
            var after = player(A, "after", "two", "b");
            var wrong = player(B, "second", "wrong", "bad");
            var ordered = new LinkedHashMap<String, SaveGroups.Image<CompoundTag>>();
            ordered.put("first", new SaveGroups.Image<>("after", after));
            ordered.put("second", new SaveGroups.Image<>("second", player(B, "second", "three", "c")));
            NbtIo.writeCompressed(before, a);
            NbtIo.writeCompressed(wrong, b);
            book.publish(ordered);
            boolean failed = false;
            try { book.recover(); } catch (IllegalStateException expected) {
                if (!expected.getCause().getMessage().contains("Trade checkpoint")) throw expected;
                failed = true;
            }
            boolean intact = failed && before.equals(NbtIo.readCompressed(a, NbtAccounter.unlimitedHeap()));
            ordered.remove("second");
            book.publish(ordered);
            NbtIo.writeCompressed(after, a);
            book.recover();
            boolean repaired = join(players, A, after);
            var proofs = Files.createDirectories(home.resolve(PROOF));
            var temp = Files.writeString(proofs.resolve(".cocoheart-12345.tmp"), "private");
            var other = Files.writeString(proofs.resolve("another.tmp"), "external");
            book.recover();
            boolean clean = Files.notExists(temp) && Files.isRegularFile(other);
            boolean separate = Files.isRegularFile(proofs.resolve(A + ".nbt"));
            var staged = TradeGuard.next(before.getCompound(TradeState.KEY).orElseThrow());
            if (!"a".equals(before.getCompound(TradeState.KEY).orElseThrow().getStringOr("handoff", ""))
                    || "a".equals(staged.getStringOr("handoff", ""))) throw new AssertionError("uncommitted state leaked");
            // 两次写入都停在玩家主档已替换但核对文件失效的窗口。保留最后确认的一代备份。
            var later = player(A, "later", "four", "next");
            var proof = proofs.resolve(A + ".nbt");
            var backup = players.resolve(A + ".dat_old");
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    TradeGuard.save(players, A.toString(), later, tmp -> {
                        NbtIo.writeCompressed(later, tmp);
                        Files.move(proof, proofs.resolve("held"));
                        Files.createDirectory(proof);
                    });
                    throw new AssertionError("accepted broken proof");
                } catch (java.io.IOException expected) {
                    if (!expected.getMessage().contains("Invalid trade checkpoint")) throw expected;
                }
                Files.delete(proof);
                Files.move(proofs.resolve("held"), proof);
                if (!after.equals(NbtIo.readCompressed(backup, NbtAccounter.unlimitedHeap()))) throw new AssertionError("backup lost");
            }
            TradeGuard.save(players, A.toString(), later, tmp -> NbtIo.writeCompressed(later, tmp));
            if (!join(players, A, later) || join(players, A, after)) throw new AssertionError("repair mismatch");
            if (!after.equals(NbtIo.readCompressed(backup, NbtAccounter.unlimitedHeap()))) throw new AssertionError("rotated retry");
            System.out.println("CRASH_BOUNDARY legacy=" + legacy + " preflight=" + intact
                    + " repaired=" + repaired + " cleanup=" + clean + " separate=" + separate);
            if (!legacy || !intact || !repaired || !clean || !separate) throw new AssertionError("unprotected");
        }
    }
}
