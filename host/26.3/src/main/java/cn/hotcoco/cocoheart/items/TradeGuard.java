package cn.hotcoco.cocoheart.items;

import cn.hotcoco.cocoheart.storage.SaveFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.storage.ValueInput;

/** 核对文件保存在世界根目录。单独恢复 players 时不能把背包和独立凭据一起回退。 */
public final class TradeGuard {
    private static final String REVISION = "handoff";
    private static final String FOLDER = "cocoheart-trade-checks";
    private static final System.Logger LOG = System.getLogger(TradeGuard.class.getName());

    private TradeGuard() {}

    static CompoundTag next(CompoundTag current) {
        CompoundTag staged = current.copy();
        if (!staged.contains("invalid")) staged.putString(REVISION, UUID.randomUUID().toString());
        return staged;
    }

    public static CompoundTag loaded(ValueInput input) {
        // 只读旧档不能凭空产生一次没有交接账本保护的版本变化。
        return TradeState.load(input);
    }

    static Path directory(Path playerDir) {
        return playerDir.toAbsolutePath().normalize().getParent().resolveSibling(FOLDER);
    }

    /** 仅在已取得世界锁、还没有玩家存盘任务时迁移。原子移动失败则停止，绝不清空重建。 */
    static void start(Path playerDir) throws IOException {
        Path folder = directory(playerDir);
        Path legacy = playerDir.resolveSibling(FOLDER);
        if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.notExists(legacy, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectory(folder);
            } else {
                if (!Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid legacy trade directory");
                Files.move(legacy, folder, StandardCopyOption.ATOMIC_MOVE);
                SaveFile.confirmDirectory(legacy.getParent());
            }
        } else if (Files.exists(legacy, LinkOption.NOFOLLOW_LINKS)) {
            LOG.log(System.Logger.Level.WARNING, "CocoHeart: old players trade directory present. Keeping world-root checkpoints. Check backup dates.");
        }
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid trade directory");
        SaveFile.confirmDirectory(folder.getParent());
        SaveFile.clearInterrupted(folder);
    }

    private static Path file(Path playerDir, UUID id) throws IOException {
        Path folder = directory(playerDir);
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Trade checkpoint directory missing");
        return folder.resolve(id + ".nbt");
    }

    private static CompoundTag read(Path file, UUID id) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid trade checkpoint");
        CompoundTag record = NbtIo.readCompressed(file, NbtAccounter.create(4L * 1024 * 1024));
        if (record.getIntOr("format", 0) != 1 || !id.toString().equals(record.getStringOr("owner", ""))) {
            throw new IOException("Unknown trade checkpoint or wrong owner");
        }
        return record.getCompound("state").orElseThrow(() -> new IOException("Missing trade state"));
    }

    static void preflight(Path playerDir, UUID id, CompoundTag player) throws IOException {
        if (player.contains(TradeState.KEY)) {
            if (player.getCompound(TradeState.KEY).isEmpty()) throw new IOException("Invalid trade snapshot");
            read(file(playerDir, id), id);
        }
    }

    /** 主档已替换、核对写入失败后，不能把尚未确认的一代再轮换进备份。 */
    public static void save(Path playerDir, String playerId, CompoundTag player, SaveFile.Writer writer) throws IOException {
        UUID id = UUID.fromString(playerId);
        Path target = playerDir.resolve(id + ".dat");
        Path backup = playerDir.resolve(id + ".dat_old");
        var state = player.getCompound(TradeState.KEY).orElse(null);
        boolean rotate = true;
        if (state != null && !state.contains("invalid")) {
            var previous = read(file(playerDir, id), id);
            if (!state.equals(previous) && Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                var onDisk = NbtIo.readCompressed(target, NbtAccounter.unlimitedHeap()).getCompound(TradeState.KEY).orElse(null);
                // 首笔交易以前，未带版本标记的正常档同样允许成为备份。
                rotate = previous == null ? onDisk == null || !onDisk.contains(REVISION) : previous.equals(onDisk);
            }
        }
        if (rotate) SaveFile.replaceKeepingBackup(target, backup, writer);
        else SaveFile.replace(target, writer);
        confirm(playerDir, playerId, player);
    }

    public static void confirm(Path playerDir, String playerId, CompoundTag player) throws IOException {
        var state = player.getCompound(TradeState.KEY).orElse(null);
        if (state == null || state.contains("invalid")) return;
        var id = UUID.fromString(playerId);
        Path proof = file(playerDir, id);
        if (state.equals(read(proof, id))) return;
        var data = new CompoundTag();
        data.putString("owner", id.toString());
        data.putInt("format", 1);
        data.put("state", state.copy());
        SaveFile.replace(proof, tmp -> NbtIo.writeCompressed(data, tmp));
    }

    public static boolean mayJoin(Path playerDir, UUID id, Optional<ValueInput> input) {
        try {
            CompoundTag expected = read(file(playerDir, id), id);
            CompoundTag actual = input.map(TradeState::load).orElse(null);
            if (expected == null) {
                if (actual == null || !actual.contains(REVISION)) return true;
            } else if (expected.equals(actual)) return true;
        } catch (RuntimeException | IOException failure) {
            LOG.log(System.Logger.Level.ERROR, "CocoHeart: unreadable trade checkpoint for " + id, failure);
        }
        LOG.log(System.Logger.Level.WARNING, "CocoHeart: trade checkpoint mismatch for " + id
                + ". Keep both copies. Restore player, world and ledger together.");
        return false;
    }
}
