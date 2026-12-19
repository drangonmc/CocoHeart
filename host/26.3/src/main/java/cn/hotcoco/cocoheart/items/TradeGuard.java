package cn.hotcoco.cocoheart.items;

import cn.hotcoco.cocoheart.storage.SaveFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.storage.ValueInput;

/** 玩家档可被单独还原。交接结清后世界仍独立保留这一人的最近一次交易及物品交接标记。 */
public final class TradeGuard {
    private static final String REVISION = "handoff";
    private static final String FOLDER = "cocoheart-trade-checks";
    private static final System.Logger LOG = System.getLogger(TradeGuard.class.getName());

    private TradeGuard() {}

    // 必须在所属地区、冻结交接快照之前换代。领取后把货移进容器时，订单号不变，背包已经不同。
    static void advance(CompoundTag state) {
        if (state != null && !state.contains("invalid")) state.putString(REVISION, UUID.randomUUID().toString());
    }

    public static CompoundTag loaded(ValueInput input) {
        var state = TradeState.load(input);
        if (state != null && !state.contains(REVISION)) advance(state);
        return state;
    }

    private static Path file(Path playerDir, UUID id) throws IOException {
        Path folder = playerDir.resolveSibling(FOLDER);
        if (!Files.notExists(folder, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid trade checkpoint directory");
        }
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

    // 主档已经完成替换、交接尚未销账。若此处突然中断，原来的交接记录还在，可由恢复流程补齐。
    public static void confirm(Path playerDir, String playerId, CompoundTag player) throws IOException {
        var state = player.getCompound(TradeState.KEY).orElse(null);
        if (state == null || !state.contains(REVISION) || state.contains("invalid")) return;
        var id = UUID.fromString(playerId);
        Path proof = file(playerDir, id);
        var previous = read(proof, id);
        if (state.equals(previous)) return;
        if (Files.notExists(proof.getParent(), LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(proof.getParent());
            SaveFile.confirmDirectory(proof.getParent().getParent());
        }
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
                // 新玩家与升级前的旧档还没有独立标记。新版标记单独失踪则必须人工核对。
                if (actual == null || !actual.contains(REVISION)) return true;
            } else if (expected.contains(REVISION) && expected.equals(actual)) {
                return true;
            }
        } catch (RuntimeException | IOException failure) {
            LOG.log(System.Logger.Level.ERROR, "CocoHeart: unreadable trade checkpoint for " + id, failure);
        }
        LOG.log(System.Logger.Level.WARNING, "CocoHeart: trade checkpoint mismatch for " + id
                + ". Keep both copies. Restore player, world and ledger together.");
        return false;
    }
}
