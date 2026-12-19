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
    private static final String CHECKED = "cocoheart:requires_trade_checkpoint";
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
        Files.createDirectories(playerDir);
        checkWritable(playerDir);
        if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.notExists(legacy, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectory(folder);
            } else {
                if (!Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid legacy trade directory");
                checkWritable(legacy);
                Files.move(legacy, folder, StandardCopyOption.ATOMIC_MOVE);
                SaveFile.confirmDirectory(legacy.getParent());
            }
        } else if (!Files.notExists(legacy, LinkOption.NOFOLLOW_LINKS)) {
            // 还原整个 players 后旧目录可能重新出现。新位置必须覆盖每一个旧身份。
            if (!Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid legacy trade directory");
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid trade directory");
            try (var entries = Files.newDirectoryStream(legacy, "*.nbt")) {
                for (Path older : entries) {
                    String name = older.getFileName().toString();
                    UUID id;
                    try {
                        id = UUID.fromString(name.substring(0, name.length() - 4));
                    } catch (IllegalArgumentException invalid) {
                        throw new IOException("Unrecognized legacy trade checkpoint " + name, invalid);
                    }
                    if (!name.equals(id + ".nbt") || read(file(playerDir, id), id) == null) {
                        throw new IOException("Missing world-root trade checkpoint for " + name
                                + ". Preserve both directories and check backup dates.");
                    }
                }
            }
            LOG.log(System.Logger.Level.WARNING, "CocoHeart: old players trade directory present. Keeping world-root checkpoints. Check backup dates.");
        }
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid trade directory");
        checkWritable(folder);
        SaveFile.confirmDirectory(folder.getParent());
        SaveFile.clearInterrupted(folder);
    }

    // 不依靠只读属性推断权限。在新建的临时文件上实际走完替换，绝不拿玩家资料试写。
    private static void checkWritable(Path dir) throws IOException {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid save directory: " + dir);
        var probe = Files.createTempFile(dir, ".cocoheart-", ".tmp");
        try {
            SaveFile.replace(probe, tmp -> Files.write(tmp, new byte[] {1}));
        } finally {
            Files.deleteIfExists(probe);
        }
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

    static void checkTarget(Path path) throws IOException {
        if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected regular player save or backup: " + path);
        }
    }

    static void preflight(Path playerDir, UUID id, CompoundTag player, CompoundTag current) throws IOException {
        savedState(current);
        if (player.contains(TradeState.KEY) && player.getCompound(TradeState.KEY).isEmpty()) {
            throw new IOException("Invalid trade snapshot");
        }
        // 老交接快照可能从磁盘继承状态，或者在写入时才转换旧回执。预检覆盖整组玩家。
        read(file(playerDir, id), id);
    }

    private record DiskState(CompoundTag state, boolean checked) {}

    private static DiskState diskState(Path target) throws IOException {
        var old = NbtIo.readCompressed(target, NbtAccounter.unlimitedHeap());
        return new DiskState(savedState(old), old.contains(CHECKED));
    }

    private static CompoundTag savedState(CompoundTag old) throws IOException {
        if (old.contains(TradeState.KEY)) {
            return old.getCompound(TradeState.KEY).orElseThrow(() -> new IOException("Invalid saved trade state"));
        }
        var legacy = old.getCompound("BukkitValues").orElse(null);
        return legacy != null && legacy.contains(ItemHandoffs.TRADE_RECEIPTS) ? TradeState.convert(legacy) : null;
    }

    private static boolean matches(CompoundTag expected, CompoundTag actual, boolean checked) {
        return expected == null ? !checked && (actual == null || !actual.contains(REVISION)) : expected.equals(actual);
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
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
                var onDisk = diskState(target);
                // 必须检查即将轮换的那一份。新数据回到原有状态时，磁盘上仍可能是上次失败的档。
                rotate = matches(previous, onDisk.state(), onDisk.checked());
                if (previous == null && !state.contains(REVISION) && state.equals(onDisk.state())) {
                    // 首次升级且交易未变，先给现有旧档建立凭据。写失败时主档和备份都不动。
                    confirm(playerDir, playerId, player);
                }
            }
            // 未发生新交接时不能虚构版本号。在本次要写的主档中单独记下它已经需要凭据。
            if (!state.contains(REVISION)) player.putBoolean(CHECKED, true);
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
            boolean checked = input.isPresent()
                    && input.get().read(CHECKED, com.mojang.serialization.Codec.PASSTHROUGH).isPresent();
            if (matches(expected, actual, checked)) return true;
        } catch (RuntimeException | IOException failure) {
            LOG.log(System.Logger.Level.ERROR, "CocoHeart: unreadable trade checkpoint for " + id, failure);
        }
        LOG.log(System.Logger.Level.WARNING, "CocoHeart: trade checkpoint mismatch for " + id
                + ". Keep both copies. Restore player, world and ledger together.");
        return false;
    }
}
