package cn.hotcoco.cocoheart.compatibility;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import org.bukkit.craftbukkit.util.ApiVersion;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** 只为服主逐份确认过的无状态消息插件提供兼容入口。既不重写插件，也不更改声明。 */
public final class MessagePlugins {
    private static final Path LIST = Path.of("config", "cocoheart-legacy-plugins.txt");
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("CocoHeart");
    private static final Set<String> KEYS = Set.of("name", "version", "main", "api-version", "author",
            "authors", "description", "website", "prefix", "commands", "permissions");

    private MessagePlugins() {}

    public static boolean accepts(JarFile jar, PluginMeta plugin) {
        boolean inspect = Boolean.getBoolean("cocoheart.inspectMessages");
        if (jar == null || !inspect && Files.notExists(LIST)) return false;
        String name = plugin.getName();
        try {
            String expected = inspect ? null : selected(name);
            if (!inspect && expected == null) return false;
            var file = Path.of(jar.getName());
            require(Files.size(file) <= 1048576, "文件超过本批适用范围");
            byte[] archive = Files.readAllBytes(file);
            require(archive.length <= 1048576, "文件大小发生变化");
            String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive));
            require(inspect || actual.equalsIgnoreCase(expected), "文件与服主确认的版本不同");
            verifySource(jar, archive);
            verify(jar, plugin, actual);
            if (inspect) {
                LOG.info("CocoHeart MESSAGE-CANDIDATE {} {}", name, actual);
                return false;
            }
            return true;
        } catch (IOException | java.security.NoSuchAlgorithmException | RuntimeException problem) {
            LOG.warn("旧插件 {} 未获兼容许可，{}", name, problem.getMessage());
            return false;
        }
    }

    // 路径可能在文件打开后被替换。清单对应的归档必须与加载器实际打开的内容一致。
    private static void verifySource(JarFile opened, byte[] archive) throws IOException {
        var seen = new HashSet<String>();
        int remaining = 8 * 1024 * 1024;
        try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(archive))) {
            for (var file = zip.getNextEntry(); file != null; file = zip.getNextEntry()) {
                var entry = opened.getJarEntry(file.getName());
                require(entry != null && seen.add(file.getName()), "归档条目已变化");
                byte[] expected = zip.readNBytes(remaining + 1);
                require(expected.length <= remaining && entry.getSize() == expected.length, "归档内容不符或过大");
                remaining -= expected.length;
                try (var in = opened.getInputStream(entry)) {
                    require(java.util.Arrays.equals(expected, in.readNBytes(expected.length + 1)), "加载内容与确认版本不符");
                }
            }
        }
        require(seen.size() == opened.size(), "归档条目不一致");
    }

    private static String selected(String name) throws IOException {
        require(Files.size(LIST) <= 65536, "兼容清单过大");
        String selected = null;
        int number = 0;
        for (String line : Files.readAllLines(LIST)) {
            number++;
            String value = (number == 1 && line.startsWith("\uFEFF") ? line.substring(1) : line).strip();
            if (value.isEmpty() || value.startsWith("#")) continue;
            var row = java.util.regex.Pattern.compile("([a-zA-Z0-9_. -]+?)\\s+([0-9A-Fa-f]{64})").matcher(value);
            require(row.matches(), "检查兼容清单第 " + number + " 行");
            if (row.group(1).equals(name)) {
                require(selected == null, "同一插件只能指定一个版本");
                selected = row.group(2);
            }
        }
        return selected;
    }

    private static void verify(JarFile jar, PluginMeta plugin, String digest) throws IOException {
        String main = plugin.getMainClass().replace('.', '/') + ".class";
        String descriptor = jar.getJarEntry("paper-plugin.yml") != null ? "paper-plugin.yml" : "plugin.yml";
        int entriesFound = 0, descriptions = 0;
        Set<String> helpers = new HashSet<>();
        for (var entries = jar.entries(); entries.hasMoreElements();) {
            var entry = entries.nextElement();
            String path = entry.getName();
            if (path.endsWith(".class")) {
                if (path.equals(main)) entriesFound++;
                else require(helpers.add(path) && helpers.size() <= 8, "辅助类重复或超过 8 个");
            }
            if (path.equals("plugin.yml") || path.equals("paper-plugin.yml")) descriptions++;
        }
        require(entriesFound == 1 && descriptions == 1, "插件入口不唯一");
        var manifest = jar.getManifest();
        require(manifest == null || manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH) == null,
                "另有外部类路径");
        // API 将缺失声明和显式拒绝都读成 false。必须回看原始描述，尊重作者明确写出的决定。
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        var yaml = new Yaml(new SafeConstructor(options));
        Object description;
        try (var in = jar.getInputStream(jar.getJarEntry(descriptor))) {
            byte[] bytes = in.readNBytes(65537);
            require(bytes.length <= 65536, "插件描述过大");
            description = yaml.load(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        }
        require(description instanceof Map<?, ?>, "无法核对插件描述");
        var keys = (Map<?, ?>) description;
        require(!keys.containsKey("folia-supported"), "保留作者的 Folia 声明");
        require(KEYS.containsAll(keys.keySet()) && plugin.getName().equals(keys.get("name"))
                && plugin.getMainClass().equals(keys.get("main")), "插件描述包含未验证的入口或依赖");
        var version = ApiVersion.getOrCreateVersion(plugin.getAPIVersion());
        require(!version.isOlderThan(ApiVersion.FLATTENING) && !version.isNewerThan(ApiVersion.CURRENT),
                "需要本服支持的明确 API 版本");
        // 此版本的全服公告已逐文件复核，仍需满足同一份服主清单和原有描述验证。
        if (SimpleAnnouncerAdapter.reviewed(jar, plugin, digest, helpers)) return;
        String owner = plugin.getMainClass().replace('.', '/');
        Set<String> needed = new HashSet<>();
        MessageCode.verify(TextHelpers.read(jar, main), owner, needed);
        TextHelpers.check(jar, owner, helpers, needed);
    }

    static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalArgumentException(reason);
    }
}
