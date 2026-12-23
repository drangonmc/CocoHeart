package cn.hotcoco.cocoheart.storage;

import com.mojang.serialization.Dynamic;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;

/** 真实压缩数据与只读文件对照。不会将旧版标识注册为原版物品。 */
public final class LegacyContentCheck {
    private static final String OLD = "hotcocodaily:calendar";
    private static Path root;
    private static int checks;

    private static CompoundTag value(String key, String id) {
        var entry = new CompoundTag();
        entry.putString(key, id);
        return entry;
    }

    private static CompoundTag list(String field, Tag... tags) {
        var root = new CompoundTag();
        var entries = new ListTag();
        for (Tag tag : tags) entries.add(tag);
        root.put(field, entries);
        return root;
    }

    private static CompoundTag block(Tag tag) {
        var section = new CompoundTag();
        section.put("block_states", list("palette", tag));
        return list("sections", section);
    }

    private static CompoundTag item(String id) {
        var entry = value("id", id);
        entry.putInt("count", 7);
        return entry;
    }

    private static CompoundTag barrel(CompoundTag item) {
        var container = list("Items", item);
        container.putString("id", "minecraft:barrel");
        return list("block_entities", container);
    }

    private static void verify(Path world, String reason) throws Exception {
        try {
            var data = new CompoundTag();
            data.putInt("DataVersion", 4903);
            LegacyContent.beforeUpgrade(world, new Dynamic<>(NbtOps.INSTANCE, data));
            if (reason != null) throw new AssertionError("accepted " + reason);
        } catch (LegacyContent.ScanFailure error) {
            if (reason == null || !error.getCause().getMessage().contains(reason)) throw error;
        }
        checks++;
    }

    private static Path region(Path world, CompoundTag data, int compression, boolean external) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var stream = new DataOutputStream(RegionFileVersion.fromId(compression).wrap(out))) {
            NbtIo.write(data, stream);
        }
        byte[] wire = out.toByteArray();
        var folder = Files.createDirectories(world.resolve("dimensions/trial/deep/sky/region"));
        var source = folder.resolve("r.-2.1.mca");
        var bytes = ByteBuffer.allocate(12288);
        bytes.putInt(4 * 1023, 513);
        bytes.position(8192);
        if (!external) {
            bytes.putInt(wire.length + 1).put((byte) compression).put(wire);
        } else {
            bytes.putInt(1).put((byte) (128 | compression));
            Files.write(folder.resolve("c.-33.63.mcc"), wire);
        }
        return Files.write(source, bytes.array());
    }

    private static void checkChunk(CompoundTag tag, String reason, int compression, boolean external) throws Exception {
        Path world = Files.createTempDirectory(root, "region-");
        Path file = region(world, tag, compression, external);
        byte[] before = Files.readAllBytes(file);
        var time = Files.getLastModifiedTime(file);
        verify(world, reason);
        if (!Arrays.equals(before, Files.readAllBytes(file)) || !time.equals(Files.getLastModifiedTime(file))) {
            throw new AssertionError("changed source");
        }
    }

    private static void checkVehicle(String suffix, CompoundTag entity, String reason) throws Exception {
        Path world = Files.createTempDirectory(root, "vehicle-");
        Path player = Files.createDirectories(world.resolve("players/data")).resolve("trial" + suffix);
        var data = new CompoundTag();
        var vehicle = new CompoundTag();
        vehicle.put("Entity", entity);
        data.put("RootVehicle", vehicle);
        NbtIo.writeCompressed(data, player);
        byte[] original = Files.readAllBytes(player);
        var time = Files.getLastModifiedTime(player);
        verify(world, reason);
        if (!Arrays.equals(original, Files.readAllBytes(player)) || !time.equals(Files.getLastModifiedTime(player))) {
            throw new AssertionError("changed player vehicle");
        }
    }

    public static void main(String[] args) throws Exception {
        // Bootstrap 会把 System.out 接到异步日志。保留独立输出，让最后的验收标记在退出前真正写完。
        var result = System.out;
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        if (args.length > 0) {
            for (String path : args) {
                try {
                    LegacyContent.check(Path.of(path));
                    result.println("SCAN_CLEAR");
                } catch (LegacyContent.ScanFailure problem) {
                    result.println("SCAN_BLOCKED " + problem.getCause().getMessage());
                }
            }
            return;
        }
        root = Files.createTempDirectory(Path.of("."), "cold-content-");
        for (int codec = 1; codec <= 4; codec++) {
            for (boolean side : new boolean[]{false, true}) {
                checkChunk(block(value("Name", OLD)), "Missing legacy block definition", codec, side);
                checkChunk(block(StringTag.valueOf(OLD)), "Missing legacy block definition", codec, side);
                checkChunk(barrel(item(OLD)), "Missing legacy item definition", codec, side);
                checkChunk(block(StringTag.valueOf("minecraft:air")), null, codec, side);
            }
        }
        var vines = value("id", "minecraft:weeping_vines");
        vines.put("properties", value("age", "25"));
        var day = value("id", OLD);
        day.put("properties", value("part", "0"));
        checkChunk(block(vines), null, 2, false);
        checkChunk(block(day), "Missing legacy block", 2, false);
        var ambiguous = value("id", "minecraft:stone");
        ambiguous.putString("Name", OLD);
        checkChunk(block(ambiguous), "Ambiguous", 2, false);
        checkChunk(block(new CompoundTag()), "Unreadable", 2, false);
        for (var pair : java.util.Map.of("block_display", "block_state", "tnt", "block_state",
                "minecart", "DisplayState", "chest_minecart", "DisplayState", "enderman", "carriedBlockState",
                "falling_block", "BlockState", "piston", "blockState").entrySet()) {
            String field = pair.getKey().equals("piston") ? "block_entities" : "Entities";
            var owner = value("id", "minecraft:" + pair.getKey());
            for (Tag missing : List.of(value("Name", OLD), value("id", OLD), StringTag.valueOf(OLD))) {
                owner.put(pair.getValue(), missing);
                checkChunk(list(field, owner), "Missing legacy block definition", 2, false);
            }
            owner.put(pair.getValue(), vines);
            checkChunk(list(field, owner), null, 2, false);
        }
        var cart = value("id", "minecraft:minecart");
        for (String suffix : List.of(".dat", ".dat_old")) {
            cart.put("DisplayState", vines);
            checkVehicle(suffix, cart, null);
            cart.put("DisplayState", value("Name", OLD));
            result.println("LEGACY_VEHICLE_CHECK " + suffix);
            checkVehicle(suffix, cart, "Missing legacy block definition");
        }
        var shortCart = value("id", "minecart");
        shortCart.put("DisplayState", value("Name", OLD));
        result.println("LEGACY_SHORT_ID_CHECK minecart");
        checkChunk(list("Entities", shortCart), "Missing legacy block definition", 2, false);
        var shortPiston = value("id", "piston");
        shortPiston.put("blockState", StringTag.valueOf(OLD));
        checkChunk(list("block_entities", shortPiston), "Missing legacy block definition", 2, false);
        for (String field : List.of("minecraft:entity_data", "EntityTag", "minecraft:block_entity_data", "BlockEntityTag")) {
            boolean blockEntity = field.equals("minecraft:block_entity_data") || field.equals("BlockEntityTag");
            String stateKey = blockEntity ? "blockState" : "DisplayState";
            var owner = value("id", blockEntity ? "minecraft:piston" : "minecraft:chest_minecart");
            var stack = item(blockEntity ? "minecraft:piston" : "minecraft:chest_minecart");
            var data = new CompoundTag();
            data.put(field, owner);
            stack.put(field.startsWith("minecraft:") ? "components" : "tag", data);
            owner.put(stateKey, value("Name", OLD));
            checkChunk(barrel(stack), "Missing legacy block definition", 2, false);
            owner.put(stateKey, vines);
            checkChunk(barrel(stack), null, 2, false);
        }
        var rider = value("id", "minecraft:block_display");
        rider.put("block_state", value("Name", OLD));
        var vehicle = value("id", "minecraft:minecart");
        vehicle.put("Passengers", list("riding", rider).getListOrEmpty("riding"));
        checkChunk(list("Entities", vehicle), "Missing legacy block definition", 2, false);
        var ordinary = item("minecraft:diamond");
        var plugin = new CompoundTag();
        plugin.put("minecraft:custom_data", rider);
        plugin.put("minecraft:block_state", value("Name", OLD));
        ordinary.put("components", plugin);
        checkChunk(barrel(ordinary), null, 2, false);
        var nested = item("minecraft:shulker_box");
        var carrier = new CompoundTag();
        carrier.put("item", item(OLD));
        nested.put("components", list("minecraft:container", carrier));
        checkChunk(barrel(nested), "Missing legacy item", 2, false);
        var plain = item("minecraft:emerald");
        var opaque = new CompoundTag();
        opaque.put("minecraft:custom_data", item(OLD));
        plain.put("components", opaque);
        checkChunk(barrel(plain), null, 2, false);
        checkChunk(list("Entities", value("id", "trial:vehicle")), "Missing legacy entity", 2, false);
        checkChunk(list("block_entities", value("id", "trial:furniture")), "Missing legacy block entity", 2, false);
        for (String file : List.of("playerdata/trial.dat", "players/data/trial.dat", "players/data/trial.dat_old",
                "players/trial.dat", "fakeplayerdata/trial.dat", "resume_fakeplayerdata/trial.dat")) {
            for (String field : List.of("EnderItems", "Inventory")) {
                Path world = Files.createTempDirectory(root, "player-");
                Path target = world.resolve(file);
                Files.createDirectories(target.getParent());
                NbtIo.writeCompressed(list(field, item(OLD)), target);
                byte[] original = Files.readAllBytes(target);
                verify(world, "Missing legacy item");
                if (!Arrays.equals(original, Files.readAllBytes(target))) throw new AssertionError("changed player");
            }
        }
        Path bad = Files.createTempDirectory(root, "bad-");
        Path file = region(bad, new CompoundTag(), 2, true);
        Path side = file.resolveSibling("c.-33.63.mcc");
        Files.move(side, side.resolveSibling("lost"));
        verify(bad, "c.-33.63.mcc");
        Files.move(side.resolveSibling("lost"), side);
        verify(bad, null);
        Files.write(file.resolveSibling("c.7.2.mcc"), new byte[]{1});
        verify(bad, "Unpaired");
        Files.delete(file.resolveSibling("c.7.2.mcc"));
        // 单独使用内置流。外置流改坐标会先因缺少对应的 .mcc 被拒，测不到索引重叠。
        bad = Files.createTempDirectory(root, "overlap-");
        file = region(bad, new CompoundTag(), 2, false);
        byte[] raw = Files.readAllBytes(file);
        ByteBuffer.wrap(raw).putInt(0, 513);
        Files.write(file, raw);
        verify(bad, "overlapping");
        Files.write(file, new byte[1024]);
        verify(bad, "Truncated");
        var current = new CompoundTag();
        current.putInt("DataVersion", SharedConstants.getCurrentVersion().dataVersion().version());
        LegacyContent.beforeUpgrade(bad, new Dynamic<>(NbtOps.INSTANCE, current));
        current.put("ServerBrands", list("x", StringTag.valueOf("Lophine"), StringTag.valueOf("CocoHeart")).getListOrEmpty("x"));
        try {
            LegacyContent.beforeUpgrade(bad, new Dynamic<>(NbtOps.INSTANCE, current));
            throw new AssertionError("old regions remain after first level upgrade");
        } catch (LegacyContent.ScanFailure expected) {
            if (!expected.getCause().getMessage().contains("Truncated")) throw expected;
            checks++;
        }
        for (String parent : List.of("region", "entities")) {
            Path unusual = Files.createTempDirectory(root, "dimension-");
            Path payload = region(unusual, block(value("Name", OLD)), 2, false);
            Files.move(payload.getParent().getParent(), unusual.resolve("dimensions/trial/deep/" + parent));
            verify(unusual, "Missing legacy block definition");
        }
        result.println("LEGACY_CONTENT_OK checks=" + checks);
    }
}
