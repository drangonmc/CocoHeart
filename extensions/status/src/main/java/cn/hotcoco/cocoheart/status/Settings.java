package cn.hotcoco.cocoheart.status;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** 每次先解析一份完整设置，通过后才替换。维度的点号仅是键名的一部分。 */
record Settings(String language, int limit, Rule defaults, Map<String, Rule> worlds) {
    record Rule(boolean pingBar, boolean regionDetails) {}
    private static final int MAX_BYTES = 256 * 1024;
    private static final Set<String> FLAGS = Set.of("ping-bar", "region-details");

    static Settings read(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("config.yml");
        try (var stream = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = stream.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) throw new IOException("config.yml");
            return parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString());
        }
    }

    static Settings parse(String text) {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(8);
        options.setCodePointLimit(MAX_BYTES);
        Object root;
        try {
            root = new Yaml(new SafeConstructor(options)).load(text);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("YAML");
        }
        var values = section(root, "config.yml");
        keys(values, Set.of("language", "report-limit", "world-defaults", "worlds"), "config.yml");
        var lang = values.get("language");
        if (!(lang instanceof String language) || !Set.of("auto", "zh", "en").contains(language)) {
            throw new IllegalArgumentException("language");
        }
        if (!(values.get("report-limit") instanceof Integer limit) || limit < 1 || limit > 10) {
            throw new IllegalArgumentException("report-limit");
        }
        var defaults = rule(values.get("world-defaults"), null);
        var worlds = new HashMap<String, Rule>();
        if (values.containsKey("worlds")) {
            for (var entry : section(values.get("worlds"), "worlds").entrySet()) {
                if (!(entry.getKey() instanceof String key) || !key.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
                    throw new IllegalArgumentException("worlds");
                }
                worlds.put(key, rule(entry.getValue(), defaults));
            }
        }
        return new Settings(language, limit, defaults, Map.copyOf(worlds));
    }

    private static Map<?, ?> section(Object value, String label) {
        if (!(value instanceof Map<?, ?> object)) throw new IllegalArgumentException(label);
        return object;
    }

    private static void keys(Map<?, ?> data, Set<String> known, String label) {
        for (var key : data.keySet()) {
            if (!(key instanceof String field) || !known.contains(field)) throw new IllegalArgumentException(label);
        }
    }

    private static Rule rule(Object value, Rule fallback) {
        var data = section(value, fallback == null ? "world-defaults" : "worlds");
        keys(data, FLAGS, fallback == null ? "world-defaults" : "worlds");
        return new Rule(flag(data, "ping-bar", fallback == null ? null : fallback.pingBar()),
                flag(data, "region-details", fallback == null ? null : fallback.regionDetails()));
    }

    private static boolean flag(Map<?, ?> data, String name, Boolean fallback) {
        var value = data.get(name);
        if (value instanceof Boolean valid) return valid;
        if (fallback != null && (!data.containsKey(name) || "default".equals(value))) return fallback;
        throw new IllegalArgumentException(name);
    }

    Rule forWorld(String key) {
        return worlds.getOrDefault(key, defaults);
    }

    boolean chinese(String playerLanguage) {
        return "zh".equals(language) || ("auto".equals(language) && "zh".equalsIgnoreCase(playerLanguage));
    }
}
