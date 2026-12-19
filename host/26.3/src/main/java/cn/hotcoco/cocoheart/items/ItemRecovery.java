package cn.hotcoco.cocoheart.items;

import cn.hotcoco.cocoheart.storage.SaveFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;

/** 只在打开世界前修复未写完的一侧。逐项核对身份，绝不按昵称或相邻格猜测。 */
final class ItemRecovery {
    private static final int FORMAT = 1;
    private final LevelStorageSource.LevelStorageAccess storage;
    private final Path file;

    ItemRecovery(LevelStorageSource.LevelStorageAccess storage) {
        this.storage = storage;
        this.file = storage.getLevelPath(LevelResource.ROOT).resolve("cocoheart-items.dat");
    }

    ItemJournal journal() {
        return new ItemJournal(file, this);
    }

    void publish(Map<String, SaveGroups.Image<CompoundTag>> images) throws IOException {
        var root = new CompoundTag();
        root.putInt("Format", FORMAT);
        var records = new ListTag();
        for (var image : images.values()) {
            var record = new CompoundTag();
            record.putString("Version", image.version());
            record.put("Snapshot", image.value());
            records.add(record);
        }
        root.put("Records", records);
        SaveFile.replace(file, tmp -> NbtIo.writeCompressed(root, tmp));
    }

    // 仅在已取得存档独占锁时遍历数据目录。跳过区块文件目录和符号链接。
    private static void clearData(Path root, boolean inside) throws IOException {
        if (!Files.isDirectory(root, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        boolean data = inside || root.getFileName().toString().equals("data");
        if (data) SaveFile.clearInterrupted(root);
        try (var children = Files.newDirectoryStream(root)) {
            for (Path path : children) {
                if (!data && java.util.Set.of("region", "entities", "poi").contains(path.getFileName().toString())) continue;
                if (Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) clearData(path, data);
            }
        }
    }

    void recover() {
        try {
            SaveFile.clearInterrupted(file.getParent());
            TradeGuard.start(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            SaveFile.clearInterrupted(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            SaveFile.clearInterrupted(storage.getLevelPath(LevelResource.PLAYER_STATS_DIR));
            clearData(file.getParent().resolve("data"), true);
            clearData(file.getParent().resolve("dimensions"), false);
            if (Files.notExists(file)) return;
            var root = ItemJournal.read(file);
            if (root.getIntOr("Format", 0) != FORMAT) throw new IOException("Unknown inventory recovery format");
            var records = root.getList("Records").orElseThrow();
            if (records.isEmpty()) return;
            // 先确认所有落点存在。若中途停止，已落盘的版本标记能令下一次恢复跳过对应记录。
            for (boolean write : List.of(false, true)) {
                for (var tag : records) {
                    var entry = (CompoundTag) tag;
                    String version = entry.getString("Version").orElseThrow();
                    var data = entry.getCompound("Snapshot").orElseThrow();
                    if (data.contains("Player")) player(data, version, write);
                    else chunk(data, version, write);
                }
            }
            publish(Map.of());
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException("CocoHeart: item recovery incomplete. Preserve the world and " + file, failure);
        }
    }

    private void player(CompoundTag data, String version, boolean write) throws IOException {
        UUID id = UUID.fromString(data.getString("Player").orElseThrow());
        Path path = storage.getLevelPath(LevelResource.PLAYER_DATA_DIR).resolve(id + ".dat");
        Path backup = path.resolveSibling(id + ".dat_old");
        // 先核对主档和轮换位置，不能等上一名玩家已经保存后才发现这里不是普通文件。
        TradeGuard.checkTarget(path);
        TradeGuard.checkTarget(backup);
        var target = Files.notExists(path) && Files.notExists(backup)
                ? data.getCompound("Initial").orElseThrow(() -> new IOException("Missing player " + id)).copy()
                : NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
        if (!target.read("UUID", UUIDUtil.CODEC).orElseThrow().equals(id)) {
            throw new IOException("Player identity mismatch " + id);
        }
        if (!write) TradeGuard.preflight(path.getParent(), id, data, target);
        if (version.equals(target.getStringOr(ItemHandoffs.STAMP, ""))) {
            if (data.contains(TradeState.KEY)) {
                if (!data.getCompound(TradeState.KEY).equals(target.getCompound(TradeState.KEY))) {
                    throw new IOException("Trade checkpoint does not match player snapshot " + id);
                }
                if (write) TradeGuard.confirm(path.getParent(), id.toString(), target);
            }
            return;
        }
        for (String name : List.of("Inventory", "EnderItems", "equipment", ItemHandoffs.CURSOR)) {
            replaceField(target, data, name);
        }
        if (data.contains(TradeState.KEY)) {
            target.put(TradeState.KEY, data.getCompound(TradeState.KEY).orElseThrow().copy());
        } else if (data.contains(ItemHandoffs.TRADE_RECEIPTS) && !target.contains(TradeState.KEY)) {
            target.put(TradeState.KEY, TradeState.convert(data));
        }
        if (data.contains("CargoRider")) {
            if (data.getBoolean("CargoRider").orElseThrow()) {
                var vehicle = data.getCompound("RootVehicle").orElseThrow();
                var attached = vehicle.read("Attach", UUIDUtil.CODEC).orElseThrow();
                if (!vehicle.getCompound("Entity").orElseThrow().read("UUID", UUIDUtil.CODEC)
                        .filter(attached::equals).isPresent()) throw new IOException("Rider vehicle identity mismatch " + id);
                for (String key : List.of("RootVehicle", "Pos", "Dimension")) {
                    if (data.contains(key)) replaceField(target, data, key);
                }
            } else {
                target.remove("RootVehicle");
            }
        }
        target.putString(ItemHandoffs.STAMP, version);
        if (write) {
            TradeGuard.save(path.getParent(), id.toString(), target, tmp -> NbtIo.writeCompressed(target, tmp));
        }
    }

    private void chunk(CompoundTag data, String version, boolean write) throws IOException {
        ResourceKey<Level> world = ResourceKey.create(Registries.DIMENSION,
                Identifier.parse(data.getString("Dimension").orElseThrow()));
        var pos = new ChunkPos(data.getInt("X").orElseThrow(), data.getInt("Z").orElseThrow());
        boolean entity = data.getBoolean("Entities").orElseThrow();
        String folder = entity ? "entities" : "region";
        var info = new RegionStorageInfo(storage.getLevelId(), world, entity ? "entities" : "chunk");
        try (var region = new RegionFileStorage(info, storage.getDimensionPath(world).resolve(folder), true)) {
            var state = region.read(pos);
            if (!entity && (state == null || !"minecraft:full".equals(state.getStringOr("Status", "")))
                    && data.contains("Initial")) {
                state = data.getCompound("Initial").orElseThrow().copy();
            }
            if (state == null) {
                if (!entity) throw new IOException("Missing container chunk " + world + " " + pos);
                state = NbtUtils.addCurrentDataVersion(new CompoundTag());
                state.store("Position", ChunkPos.CODEC, pos);
                state.put("Entities", new ListTag());
            }
            if (version.equals(state.getStringOr(ItemHandoffs.STAMP, ""))) return;
            String listName = entity ? "Entities" : "block_entities";
            if (!state.contains(listName)) state.put(listName, new ListTag());
            ListTag targets = state.getList(listName).orElseThrow(() -> new IOException("Invalid list " + listName));
            var changes = data.getCompound("Edits").orElseThrow();
            for (String id : changes.keySet()) {
                var change = changes.getCompound(id).orElseThrow();
                if (entity) restoreEntity(targets, UUID.fromString(id), change);
                else ContainerBlocks.restore(state, pos, BlockPos.of(Long.parseLong(id)), change);
            }
            state.putString(ItemHandoffs.STAMP, version);
            if (write) {
                region.write(pos, state);
                region.flush();
                SaveFile.confirmDirectory(storage.getDimensionPath(world).resolve(folder));
            }
        }
    }

    private static void restoreEntity(ListTag targets, UUID id, CompoundTag data) throws IOException {
        int match = -1;
        for (int i = 0; i < targets.size(); i++) {
            var entity = targets.getCompound(i).orElseThrow();
            if (!entity.read("UUID", UUIDUtil.CODEC).filter(id::equals).isPresent()) continue;
            if (match >= 0) throw new IOException("Duplicate entity " + id);
            match = i;
        }
        if (data.contains("CargoMove")) {
            restoreCargo(targets, match, id, data);
            return;
        }
        if (!data.contains("CocoHeartDrop")) {
            if (match < 0) throw new IOException("Missing cargo vehicle " + id);
            restoreItems(targets.getCompound(match).orElseThrow(), data);
            return;
        }
        if (match >= 0) {
            if (!"minecraft:item".equals(targets.getCompound(match).orElseThrow().getStringOr("id", ""))) {
                throw new IOException("Unexpected entity " + id);
            }
            targets.remove(match);
        }
        if (data.getBoolean("CocoHeartDrop").orElseThrow()) {
            if (!"minecraft:item".equals(data.getStringOr("id", ""))
                    || !data.read("UUID", UUIDUtil.CODEC).orElseThrow().equals(id)) {
                throw new IOException("Invalid item identity " + id);
            }
            var drop = data.copy();
            drop.remove("CocoHeartDrop");
            drop.remove("DropTransit");
            drop.remove("cocoheart:tracked_drop");
            targets.add(drop);
        }
    }

    private static void restoreCargo(ListTag targets, int match, UUID id, CompoundTag data) throws IOException {
        String type = data.getString("id").orElseThrow();
        if (match >= 0 && !type.equals(targets.getCompound(match).orElseThrow().getStringOr("id", ""))) {
            throw new IOException("Cargo vehicle type changed " + id);
        }
        String stage = data.getString("CargoMove").orElseThrow();
        if (stage.equals("removed")) {
            if (match >= 0) targets.remove(match);
            return;
        }
        if (!stage.equals("arrived") && !stage.equals("departing")) {
            throw new IOException("Unknown cargo handoff " + stage);
        }
        var snapshot = data.getCompound("CargoSnapshot").orElseThrow();
        if (!type.equals(snapshot.getStringOr("id", ""))
                || !snapshot.read("UUID", UUIDUtil.CODEC).orElseThrow().equals(id)) {
            throw new IOException("Cargo identity mismatch " + id);
        }
        if (match >= 0) targets.set(match, snapshot.copy());
        else targets.add(snapshot.copy());
    }

    static void restoreItems(CompoundTag target, CompoundTag data) throws IOException {
        if (!target.getString("id").orElseThrow().equals(data.getString("id").orElseThrow())) {
            throw new IOException("Container type changed");
        }
        replaceField(target, data, "Items");
    }

    private static void replaceField(CompoundTag target, CompoundTag source, String key) {
        if (source.contains(key)) target.put(key, source.get(key).copy());
        else target.remove(key);
    }
}
