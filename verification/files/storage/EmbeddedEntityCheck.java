package cn.hotcoco.cocoheart.storage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;

/** 仅在原版的实体字段中解释 id，不能把插件资料、文字或同名字段当作游戏实体。 */
public final class EmbeddedEntityCheck {
    private static final String MISSING = "example:missing_rider";
    private static final String ENTITY = "Missing legacy entity definition";
    private static final String BLOCK = "Missing legacy block definition";
    private static final java.io.PrintStream REPORT = System.out;
    private static int checks;
    private static int failures;

    private static CompoundTag entry(String id) {
        var result = new CompoundTag();
        result.putString("id", id);
        return result;
    }

    private static CompoundTag child(String key, CompoundTag data) {
        var result = new CompoundTag();
        result.put(key, data);
        return result;
    }

    private static CompoundTag list(String key, CompoundTag data) {
        var result = new CompoundTag();
        var rows = new ListTag();
        rows.add(data);
        result.put(key, rows);
        return result;
    }

    private static CompoundTag block(String id, CompoundTag fields) {
        fields.putString("id", "minecraft:" + id);
        return list("block_entities", fields);
    }

    private static void player(String label, CompoundTag data, String expected) throws Exception {
        test(label, data, expected, true);
    }

    private static void chunk(String label, CompoundTag data, String expected) throws Exception {
        test(label, data, expected, false);
    }

    private static void test(String label, CompoundTag data, String expected, boolean playerFile) throws Exception {
        Path dir = Files.createTempDirectory(Path.of("."), "nested-");
        Path player = null;
        byte[] before = null;
        if (playerFile) {
            player = Files.createDirectories(dir.resolve("players/data")).resolve("example.dat");
            NbtIo.writeCompressed(data, player);
            before = Files.readAllBytes(player);
        }
        try {
            if (player == null) LegacyContent.chunk(data, dir.resolve("test.mca"), 0);
            else LegacyContent.check(dir);
            if (expected != null) {
                REPORT.println("NESTED_MISSED " + label);
                failures++;
            }
        } catch (java.io.IOException e) {
            Throwable cause = e instanceof LegacyContent.ScanFailure ? e.getCause() : e;
            if (expected == null || !cause.getMessage().startsWith(expected)) {
                REPORT.println("NESTED_WRONG " + label + " " + cause.getMessage());
                failures++;
            }
        }
        if (player != null && !java.util.Arrays.equals(before, Files.readAllBytes(player))) {
            throw new AssertionError("player changed");
        }
        checks++;
    }

    public static void main(String[] args) throws Exception {
        var out = System.out;
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        for (String id : List.of(MISSING, "minecraft:pig", "pig")) {
            String reason = id.equals(MISSING) ? ENTITY : null;
            var entity = entry(id);
            player("player vehicle", child("RootVehicle", child("Entity", entity)), reason);
            chunk("spawner", block("mob_spawner", child("SpawnData", child("entity", entity))), reason);
            chunk("potentials", block("mob_spawner", list("SpawnPotentials", child("data", child("entity", entity)))), reason);
            chunk("bees", block("beehive", list("bees", child("entity_data", entity))), reason);
            chunk("trial active", block("trial_spawner", child("spawn_data", child("entity", entity))), reason);
            for (String config : List.of("normal_config", "ominous_config")) {
                chunk("trial " + config, block("trial_spawner", child(config,
                        list("spawn_potentials", child("data", child("entity", entity))))), reason);
            }
            var bees = child("components", list("minecraft:bees", child("entity_data", entity)));
            bees.putString("id", "minecraft:beehive");
            bees.putInt("count", 1);
            player("player hive item", list("Inventory", bees), reason);
            var minecart = child("SpawnData", child("entity", entity));
            minecart.putString("id", "minecraft:spawner_minecart");
            chunk("spawner cart", list("Entities", minecart), reason);
        }
        var display = child("block_state", entry("example:missing_state"));
        display.putString("id", "minecraft:block_display");
        player("player nested state", child("RootVehicle", child("Entity", display)), BLOCK);
        chunk("embedded spawner state", block("mob_spawner", child("SpawnData", child("entity", display))), BLOCK);
        player("player opaque", child("BukkitValues", child("RootVehicle", child("Entity", entry(MISSING)))), null);
        chunk("same field names", block("barrel", child("SpawnData", child("entity", entry(MISSING)))), null);
        chunk("same bee field", block("barrel", list("bees", child("entity_data", entry(MISSING)))), null);
        player("player unrelated", child("plugin_data", child("Entity", entry(MISSING))), null);
        var inner = child("SpawnData", child("entity", entry(MISSING)));
        inner.putString("id", "minecraft:spawner_minecart");
        player("player moving spawner", child("RootVehicle", child("Entity", inner)), ENTITY);
        chunk("spawner as cargo", block("mob_spawner", child("SpawnData", child("entity", inner))), ENTITY);
        chunk("unrelated potentials", block("barrel", list("SpawnPotentials",
                child("data", child("entity", entry(MISSING))))), null);
        chunk("opaque bees", block("beehive", child("minecraft:custom_data",
                list("minecraft:bees", child("entity_data", entry(MISSING))))), null);
        chunk("barrel unrelated hive data", block("barrel", list("minecraft:bees",
                child("entity_data", entry(MISSING)))), null);
        chunk("empty spawner", block("mob_spawner", child("SpawnData", child("entity", new CompoundTag()))), null);
        var configReference = new CompoundTag();
        configReference.putString("normal_config", "minecraft:trial_chamber/breeze");
        chunk("trial definition reference", block("trial_spawner", configReference), null);
        for (String name : List.of("arrow", "spectral_arrow", "trident")) {
            var arrow = entry("minecraft:" + name);
            arrow.put("inBlockState", entry("example:missing_state"));
            chunk(name, list("Entities", arrow), BLOCK);
            arrow.put("inBlockState", entry("minecraft:stone"));
            chunk(name + " normal", list("Entities", arrow), null);
        }
        for (String name : List.of("ShoulderEntityLeft", "ShoulderEntityRight")) {
            player(name, child(name, entry(MISSING)), ENTITY);
            player(name + " normal", child(name, entry("minecraft:parrot")), null);
        }
        player("saved pearl", list("ender_pearls", entry(MISSING)), ENTITY);
        player("normal pearl", list("ender_pearls", entry("minecraft:ender_pearl")), null);
        var falling = entry("minecraft:falling_block");
        falling.put("BlockState", entry("minecraft:beehive"));
        var tile = list("bees", child("entity_data", entry(MISSING)));
        tile.putString("id", "minecraft:beehive");
        falling.put("TileEntityData", tile);
        chunk("falling hive", list("Entities", falling), ENTITY);
        for (String field : List.of("EntityTag", "BlockEntityTag", "minecraft:entity_data", "minecraft:block_entity_data")) {
            player("plugin " + field, child("plugin_data", child(field, entry(MISSING))), null);
        }
        String broken = "Invalid legacy ";
        var malformed = new CompoundTag();
        malformed.putString("SpawnData", "broken");
        chunk("bad SpawnData", block("mob_spawner", malformed), broken);
        var badSpawn = new CompoundTag();
        badSpawn.putInt("entity", 3);
        chunk("bad spawn entity", block("mob_spawner", child("SpawnData", badSpawn)), broken);
        var badWeight = new CompoundTag();
        badWeight.putInt("data", 4);
        chunk("bad weight", block("mob_spawner", list("SpawnPotentials", badWeight)), broken);
        var badBee = new CompoundTag();
        badBee.putString("entity_data", "broken");
        chunk("bad bee", block("beehive", list("bees", badBee)), broken);
        var wrongList = new CompoundTag();
        wrongList.putInt("bees", 4);
        chunk("bad hive", block("beehive", wrongList), broken);
        var stringConfig = new CompoundTag();
        stringConfig.putInt("ominous_config", 9);
        chunk("bad trial config", block("trial_spawner", stringConfig), broken);
        var scalarId = new CompoundTag();
        scalarId.putInt("id", 42);
        chunk("bad entity id", block("mob_spawner", child("SpawnData", child("entity", scalarId))), broken);
        out.println("NESTED_RESULTS missed=" + failures + " checks=" + checks);
        if (failures != 0) throw new AssertionError("missed " + failures + " of " + checks);
        out.println("NESTED_LEGACY_OK checks=" + checks);
    }
}
