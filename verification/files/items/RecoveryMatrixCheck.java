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

/** 在两人恢复前、旧档升级中及同一凭据重试时逐一核对原件。 */
public final class RecoveryMatrixCheck {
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

    private static CompoundTag legacy(CompoundTag data) {
        var old = new CompoundTag();
        old.put(ItemHandoffs.TRADE_RECEIPTS, data.getCompound(TradeState.KEY).orElseThrow());
        data.remove(TradeState.KEY);
        data.put("BukkitValues", old);
        return data;
    }

    private static void save(Path dir, CompoundTag data) throws Exception {
        TradeGuard.save(dir, A.toString(), data, tmp -> NbtIo.writeCompressed(data, tmp));
    }

    private static boolean intact(Path file, CompoundTag data) throws Exception {
        return Files.exists(file) && data.equals(NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap()));
    }

    private static boolean preflight(LevelStorageSource source, String kind) throws Exception {
        try (var storage = source.createAccess(kind)) {
            var dir = Files.createDirectories(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            var recovery = new ItemRecovery(storage);
            recovery.recover();
            var a = dir.resolve(A + ".dat");
            var b = dir.resolve(B + ".dat");
            var old = player(A, "old", "first", "1");
            var before = player(B, "old", "second", "3");
            var snapshot = player(B, "new", "second", "4");
            var existing = snapshot.getCompound(TradeState.KEY).orElseThrow();
            snapshot.remove(TradeState.KEY);
            if (kind.equals("legacy")) {
                before.remove(TradeState.KEY);
                snapshot.put(ItemHandoffs.TRADE_RECEIPTS, existing);
            }
            NbtIo.writeCompressed(old, a);
            NbtIo.writeCompressed(before, b);
            var proofs = TradeGuard.directory(dir);
            var broken = Files.writeString(proofs.resolve(B + ".nbt"), "broken");
            var group = new LinkedHashMap<String, SaveGroups.Image<CompoundTag>>();
            group.put("first", new SaveGroups.Image<>("new", player(A, "new", "first", "2")));
            group.put("second", new SaveGroups.Image<>("new", snapshot));
            recovery.publish(group);
            try { recovery.recover(); throw new AssertionError("accepted damaged proof"); }
            catch (IllegalStateException expected) {
                if (!(expected.getCause() instanceof java.io.IOException)) throw expected;
            }
            return intact(a, old) && intact(b, before) && Files.notExists(dir.resolve(A + ".dat_old"))
                    && Files.notExists(proofs.resolve(A + ".nbt")) && Files.readString(broken).equals("broken")
                    && Files.exists(storage.getLevelPath(LevelResource.ROOT).resolve("cocoheart-items.dat"));
        }
    }

    private static boolean retry(LevelStorageSource source) throws Exception {
        try (var storage = source.createAccess("same-proof")) {
            var dir = Files.createDirectories(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            new ItemRecovery(storage).recover();
            var old = player(A, "0", "first", "0");
            var changed = player(A, "1", "other", "1");
            var reverted = player(A, "2", "first", "0");
            save(dir, old);
            var proof = TradeGuard.directory(dir).resolve(A + ".nbt");
            var hold = proof.resolveSibling("held");
            try {
                TradeGuard.save(dir, A.toString(), changed, tmp -> {
                    NbtIo.writeCompressed(changed, tmp);
                    Files.move(proof, hold);
                    Files.createDirectory(proof);
                });
                throw new AssertionError("missing failure");
            } catch (java.io.IOException expected) {
                if (!intact(dir.resolve(A + ".dat"), changed)) throw expected;
            }
            Files.delete(proof);
            Files.move(hold, proof);
            if (join(dir, A, changed)) throw new AssertionError("admitted unconfirmed");
            save(dir, reverted);
            return intact(dir.resolve(A + ".dat_old"), old) && join(dir, A, reverted);
        }
    }

    private static boolean upgrade(LevelStorageSource source) throws Exception {
        try (var storage = source.createAccess("upgrade")) {
            var dir = Files.createDirectories(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            new ItemRecovery(storage).recover();
            var old = legacy(player(A, "0", "old", null));
            var target = dir.resolve(A + ".dat");
            var backup = dir.resolve(A + ".dat_old");
            var proof = TradeGuard.directory(dir).resolve(A + ".nbt");
            NbtIo.writeCompressed(old, target);
            var next = player(A, "1", "old", null);
            // 在写主档的回调开始时观察旧档的凭据是否已安全建立。
            boolean[] protectedFirst = {false};
            try {
                TradeGuard.save(dir, A.toString(), next, tmp -> {
                    protectedFirst[0] = Files.isRegularFile(proof) && join(dir, A, old);
                    throw new java.io.IOException("stop before replace");
                });
                throw new AssertionError();
            } catch (java.io.IOException expected) {
                if (!"stop before replace".equals(expected.getMessage())) throw expected;
            }
            if (!intact(target, old) || !join(dir, A, old)) throw new AssertionError("upgrade lockout");
            save(dir, next);
            return protectedFirst[0] && intact(backup, old) && join(dir, A, next);
        }
    }

    private static boolean both(LevelStorageSource source, boolean partial) throws Exception {
        try (var storage = source.createAccess(partial ? "partial" : "empty")) {
            var dir = Files.createDirectories(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            TradeGuard.start(dir);
            var folder = TradeGuard.directory(dir);
            save(dir, player(A, "0", "old", "0"));
            var legacy = Files.createDirectory(dir.resolveSibling(PROOF));
            var held = Files.move(folder.resolve(A + ".nbt"), legacy.resolve(A + ".nbt"));
            if (partial) Files.copy(held, folder.resolve(B + ".nbt"));
            try { TradeGuard.start(dir); return false; }
            catch (java.io.IOException expected) {
                return Files.isRegularFile(held) && Files.notExists(folder.resolve(A + ".nbt"));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Path dir = Files.createTempDirectory(Path.of("."), "restore-matrix-");
        var source = new LevelStorageSource(dir, dir.resolve("backups"), null, null);
        boolean disk = preflight(source, "disk"), legacy = preflight(source, "legacy");
        boolean retry = retry(source), first = upgrade(source), empty = both(source, false), partial = both(source, true);
        System.out.println("RECOVERY_MATRIX disk=" + disk + " legacy=" + legacy + " retry=" + retry
                + " first=" + first + " empty=" + empty + " partial=" + partial);
        if (!disk || !legacy || !retry || !first || !empty || !partial) throw new AssertionError("unsafe recovery");
    }
}
