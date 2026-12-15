package cn.hotcoco.cocoheart.items;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;

/** 让恢复遇到错人、重复执行、第一次存档三种情况。只在新目录写临时角色。 */
public final class RecoveryCheck {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        Path dir = Files.createTempDirectory(Path.of("."), "item-recovery-");
        var source = new LevelStorageSource(dir, dir.resolve("backups"), null, null);
        try (var storage = source.createAccess("fixture")) {
            var book = new ItemRecovery(storage);
            var a = UUID.randomUUID();
            var b = UUID.randomUUID();
            var players = Files.createDirectories(storage.getLevelPath(LevelResource.PLAYER_DATA_DIR));
            Path alice = players.resolve(a + ".dat");
            Path bob = players.resolve(b + ".dat");
            var entries = Map.of("a", image(a, "first", 2), "b", image(b, "second", 5));
            NbtIo.writeCompressed(player(a, 7), alice);
            NbtIo.writeCompressed(player(a, 7), bob);
            book.publish(entries);
            try {
                book.recover();
                throw new AssertionError("identity mismatch ignored");
            } catch (IllegalStateException expected) {
                require(expected.getCause().getMessage().contains("identity mismatch"), "wrong failure");
                require(count(alice) == 7 && count(bob) == 7, "changed before preflight");
            }
            NbtIo.writeCompressed(player(b, 0), bob);
            book.recover();
            require(count(alice) == 2 && count(bob) == 5, "wrong final owners");
            // 模拟文件已替换，清理恢复记录前进程中断。已确认的文件不能再次写回旧值。
            var newer = player(a, 1);
            newer.putString(ItemHandoffs.STAMP, "first");
            NbtIo.writeCompressed(newer, alice);
            book.publish(entries);
            book.recover();
            book.recover();
            require(count(alice) == 1 && count(bob) == 5, "duplicate recovery");
            var firstLogin = UUID.randomUUID();
            var initial = image(firstLogin, "new", 13);
            initial.value().put("Initial", player(firstLogin, 0));
            book.publish(Map.of("new", initial));
            book.recover();
            require(count(players.resolve(firstLogin + ".dat")) == 13, "new player missing");
            repeatPlayerSave(storage, alice, bob, a, b);
        }
        System.out.println("ITEM_RECOVERY_OK identity preflight idempotence first-login");
    }

    @SuppressWarnings("unchecked")
    private static void repeatPlayerSave(LevelStorageSource.LevelStorageAccess storage, Path alice, Path bob,
                                         UUID a, UUID b) throws Exception {
        var transfers = new ItemHandoffs(storage);
        var access = ItemHandoffs.class.getDeclaredField("groups");
        access.setAccessible(true);
        var groups = (SaveGroups<CompoundTag>) access.get(transfers);
        groups.record(Map.of("p/" + a, image(a, "", 8).value(), "p/" + b, image(b, "", 11).value()));
        var first = transfers.playerCheckpoint(a.toString());
        var original = player(a, 8);
        require(first.prepare(original), "first publication missing");
        NbtIo.writeCompressed(original, alice);
        first.written();
        var file = storage.getLevelPath(LevelResource.ROOT).resolve("cocoheart-items.dat");
        var saved = Files.readAllBytes(file);
        var repeated = transfers.playerCheckpoint(a.toString());
        var newer = player(a, 7);
        require(repeated.prepare(newer), "repeated save missing");
        NbtIo.writeCompressed(newer, alice);
        repeated.written();
        require(java.util.Arrays.equals(saved, Files.readAllBytes(file)), "unnecessary shared rewrite");
        new ItemRecovery(storage).recover();
        require(count(alice) == 7 && count(bob) == 11, "replayed confirmed side or missed other player");

        // 新的一次交换必须使用新凭据，上一轮留下的确认不能用于新背包。
        // 重启后必须使用新会话，不能再让已结束的旧写入者接管刚恢复的文件。
        transfers = new ItemHandoffs(storage);
        groups = (SaveGroups<CompoundTag>) access.get(transfers);
        var stale = transfers.playerCheckpoint(a.toString());
        groups.record(Map.of("p/" + a, image(a, "", 3).value()));
        require(!stale.prepare(player(a, 7)), "old capture accepted for new edit");
        var fresh = player(a, 3);
        require(transfers.playerCheckpoint(a.toString()).prepare(fresh)
                && !fresh.getString(ItemHandoffs.STAMP).equals(original.getString(ItemHandoffs.STAMP)), "old stamp reused");
    }

    private static SaveGroups.Image<CompoundTag> image(UUID player, String version, int count) {
        var tag = player(player, count);
        tag.putString("Player", player.toString());
        return new SaveGroups.Image<>(version, tag);
    }

    private static CompoundTag player(UUID player, int count) {
        var tag = new CompoundTag();
        tag.store("UUID", UUIDUtil.CODEC, player);
        var stack = new CompoundTag();
        stack.putInt("count", count);
        stack.putString("id", "minecraft:emerald");
        stack.putByte("Slot", (byte) 4);
        var list = new ListTag();
        list.add(stack);
        tag.put("Inventory", list);
        return tag;
    }

    private static int count(Path path) throws Exception {
        return NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap()).getList("Inventory").orElseThrow()
                .getCompound(0).orElseThrow().getInt("count").orElseThrow();
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
