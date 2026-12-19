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

/** 多人恢复中第二人的磁盘状态异常，不得提前改变第一人。旧档留下第一份凭据后才能要求它存在。 */
public final class RestoreTargetCheck {
    private static final UUID A = UUID.randomUUID(), B = UUID.randomUUID();

    private static CompoundTag data(UUID id, String revision) {
        var result = new CompoundTag();
        result.store("UUID", UUIDUtil.CODEC, id);
        result.putString("Player", id.toString());
        result.putString(ItemHandoffs.STAMP, revision);
        var state = new CompoundTag();
        state.putString("handoff", revision);
        result.put(TradeState.KEY, state);
        return result;
    }

    private static void save(Path dir, UUID id, CompoundTag data) throws Exception {
        TradeGuard.save(dir, id.toString(), data, tmp -> NbtIo.writeCompressed(data, tmp));
    }

    private static boolean preflight(LevelStorageSource source, boolean backup) throws Exception {
        try (var storage = source.createAccess(backup ? "bad-backup" : "bad-state")) {
            var dir = Files.createDirectories(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            var recovery = new ItemRecovery(storage);
            recovery.recover();
            save(dir, A, data(A, "first"));
            save(dir, B, data(B, "second"));
            Path file = dir.resolve(A + ".dat"), proof = TradeGuard.directory(dir).resolve(A + ".nbt");
            var prior = Files.readAllBytes(file);
            var priorProof = Files.readAllBytes(proof);
            if (backup) {
                Files.createDirectory(dir.resolve(B + ".dat_old"));
            } else {
                var malformed = data(B, "second");
                malformed.putInt(TradeState.KEY, 42);
                NbtIo.writeCompressed(malformed, dir.resolve(B + ".dat"));
            }
            var group = new LinkedHashMap<String, SaveGroups.Image<CompoundTag>>();
            for (var id : java.util.List.of(A, B)) group.put(id.toString(), new SaveGroups.Image<>("next", data(id, "next")));
            recovery.publish(group);
            try {
                recovery.recover();
                throw new AssertionError("invalid player target accepted");
            } catch (IllegalStateException expected) {
                if (!(expected.getCause() instanceof java.io.IOException)) throw expected;
            }
            return java.util.Arrays.equals(prior, Files.readAllBytes(file))
                    && java.util.Arrays.equals(priorProof, Files.readAllBytes(proof))
                    && Files.notExists(dir.resolve(A + ".dat_old"))
                    && Files.isRegularFile(storage.getLevelPath(LevelResource.ROOT).resolve("cocoheart-items.dat"));
        }
    }

    private static boolean join(Path dir, CompoundTag data) {
        var input = TagValueInput.create(ProblemReporter.DISCARDING, HolderLookup.Provider.create(java.util.stream.Stream.empty()), data);
        return TradeGuard.mayJoin(dir, A, Optional.of(input));
    }

    private static boolean upgraded(LevelStorageSource source) throws Exception {
        try (var storage = source.createAccess("upgrade")) {
            var dir = Files.createDirectories(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            new ItemRecovery(storage).recover();
            var path = dir.resolve(A + ".dat");
            var legacy = data(A, "old");
            var receipt = new CompoundTag();
            receipt.putString("order", "first");
            legacy.remove(TradeState.KEY);
            var values = new CompoundTag();
            values.put(ItemHandoffs.TRADE_RECEIPTS, receipt);
            legacy.put("BukkitValues", values);
            NbtIo.writeCompressed(legacy, path);
            if (!join(dir, legacy)) throw new AssertionError("old file blocked");
            var changed = data(A, "new");
            changed.put(TradeState.KEY, receipt.copy());
            save(dir, A, changed);
            var current = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
            if (!join(dir, current)) throw new AssertionError("migration blocked");
            Path proof = TradeGuard.directory(dir).resolve(A + ".nbt");
            var held = Files.move(proof, dir.resolve("held-proof"));
            boolean blocked = !join(dir, current);
            Files.move(held, proof);
            return blocked && join(dir, current);
        }
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Path dir = Files.createTempDirectory(Path.of("."), "restore-target-");
        var source = new LevelStorageSource(dir, dir.resolve("backups"), null, null);
        boolean state = preflight(source, false), backup = preflight(source, true), upgrade = upgraded(source);
        System.out.println("RESTORE_TARGET state=" + state + " backup=" + backup + " upgrade=" + upgrade);
        if (!state || !backup || !upgrade) throw new AssertionError("unprotected target");
    }
}
