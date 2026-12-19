package cn.hotcoco.cocoheart.storage;

import com.mojang.serialization.Dynamic;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;

/** 升级前查旧方块和物品。交给游戏解码后，缺失的注册项可能已经变成了空气。 */
public final class LegacyContent {
    private static final Set<String> ITEMS = Set.of(
            "Items", "Inventory", "EnderItems", "SelectedItem", "HandItems", "ArmorItems", "Item",
            "item", "RecordItem", "Book", "book", "buy", "buyB", "sell", "SaddleItem", "ArmorItem",
            "minecraft:charged_projectiles", "minecraft:bundle_contents", "minecraft:use_remainder");
    private static final Set<String> OPAQUE = Set.of(
            "PublicBukkitValues", "BukkitValues", "minecraft:custom_data", "custom_data", "cocoheart:trade_state");

    private LegacyContent() {}

    public static final class ScanFailure extends IOException {
        private ScanFailure(Path root, IOException cause) {
            super("CocoHeart: legacy content check stopped before upgrade. Keep the original and review " + root, cause);
        }
    }

    public static void beforeUpgrade(Path world, Dynamic<?> data) throws ScanFailure {
        int version = NbtUtils.getDataVersion(data);
        // 升级过主档不代表每个区块都已访问过。旧服历史保留下来时仍要检查。
        if (version < SharedConstants.getCurrentVersion().dataVersion().version()
                || data.get("ServerBrands").asStream().anyMatch(brand -> "Lophine".equals(brand.asString("")))
                || Boolean.getBoolean("cocoheart.checkContent")) {
            check(world);
        }
    }

    public static void check(Path world) throws ScanFailure {
        Path root = world.toAbsolutePath().normalize();
        try {
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid world directory");
            for (String name : new String[]{"region", "entities", "DIM-1", "DIM1", "dimensions"}) {
                Path path = root.resolve(name);
                if (exists(path)) regions(path);
            }
            for (String name : new String[]{"playerdata", "players", "fakeplayerdata", "resume_fakeplayerdata"}) {
                Path path = root.resolve(name);
                if (!exists(path)) continue;
                players(path);
                if (name.equals("players") && exists(path.resolve("data"))) players(path.resolve("data"));
            }
        } catch (IOException e) {
            throw new ScanFailure(root, e);
        } catch (RuntimeException e) {
            throw new ScanFailure(root, new IOException("Cannot decode legacy storage", e));
        }
    }

    private static boolean exists(Path path) throws IOException {
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return false;
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid save directory: " + path);
        return true;
    }

    private static void regions(Path root) throws IOException {
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                String name = dir.getFileName().toString();
                if (name.equals("region") || name.equals("entities")) {
                    // 维度路径本身也可能含 region 或 entities，不能在同名父目录提前结束。
                    LegacyRegions.inspect(dir, LegacyContent::chunk);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                if (attributes.isSymbolicLink() || attributes.isOther()) throw new IOException("Linked or special entry: " + path);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void players(Path path) throws IOException {
        try (var files = Files.newDirectoryStream(path)) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (!name.endsWith(".dat") && !name.endsWith(".dat_old")) continue;
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid player file: " + file);
                try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                     var in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(stream)))) {
                    CompoundTag player = NbtIo.read(in, NbtAccounter.uncompressedQuota());
                    if (in.read() != -1) throw new IOException("Trailing player data: " + file);
                    inspect(player, "player", file, -1);
                }
            }
        }
    }

    static void chunk(CompoundTag chunk, Path file, int index) throws IOException {
        CompoundTag data = chunk.getCompound("Level").orElse(chunk);
        for (String name : new String[]{"sections", "Sections"}) {
            for (Tag section : data.getListOrEmpty(name)) {
                if (!(section instanceof CompoundTag fields)) throw new IOException("Invalid section in " + file);
                var states = fields.getCompoundOrEmpty("block_states");
                palette(states.getListOrEmpty("palette"), file, index);
                palette(fields.getListOrEmpty("Palette"), file, index);
            }
        }
        for (String name : new String[]{"block_entities", "TileEntities", "Entities", "entities"}) {
            inspect(data.getListOrEmpty(name), name, file, index);
        }
    }

    private static void palette(ListTag palette, Path file, int index) throws IOException {
        for (Tag entry : palette) {
            String name = switch (entry) {
                case StringTag text -> text.value();
                case CompoundTag state -> {
                    // 26.2 写 Name / Properties。26.3 带属性的方块写 id / properties。
                    if (state.contains("Name") && state.contains("id")) {
                        throw new IOException("Ambiguous block palette in " + file);
                    }
                    yield state.getStringOr("id", state.getStringOr("Name", ""));
                }
                default -> "";
            };
            if (name.isEmpty()) throw new IOException("Unreadable block palette in " + file);
            requireKnown(name, BuiltInRegistries.BLOCK, "block", file, index);
        }
    }

    private static void inspect(Tag value, String field, Path file, int index) throws IOException {
        if (value instanceof ListTag list) {
            for (Tag tag : list) inspect(tag, field, file, index);
        } else if (value instanceof CompoundTag tag) {
            String id = tag.getStringOr("id", "");
            if (field.equals("Entities") || field.equals("entities") || field.equals("Passengers")) {
                requireKnown(id, BuiltInRegistries.ENTITY_TYPE, "entity", file, index);
            } else if (field.equals("block_entities") || field.equals("TileEntities")) {
                requireKnown(id, BuiltInRegistries.BLOCK_ENTITY_TYPE, "block entity", file, index);
            } else if (tag.contains("count") || tag.contains("Count") || tag.contains("Slot") || ITEMS.contains(field)) {
                requireKnown(id, BuiltInRegistries.ITEM, "item", file, index);
            }
            for (var entry : tag.entrySet()) {
                // 玩家自己写的书、注释、业务编号和插件原始标签都不当作真实物品。
                if (!OPAQUE.contains(entry.getKey())) inspect(entry.getValue(), entry.getKey(), file, index);
            }
        }
    }

    private static void requireKnown(String name, Registry<?> registry, String kind, Path file, int index) throws IOException {
        // 原版旧名称由官方升级器负责，不能在改名之前用 26.3 的表拒绝它们。
        if (!name.contains(":") || name.startsWith("minecraft:")) return;
        Identifier key = Identifier.tryParse(name);
        if (key == null || !registry.containsKey(key)) {
            throw new IOException("Missing legacy " + kind + " definition " + (key == null ? "(invalid)" : key)
                    + " in " + file + (index < 0 ? "" : " at region slot " + index));
        }
    }
}
