package cn.hotcoco.cocoheart.launch;

import io.papermc.paperclip.Main;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 在 Paperclip 前按包内的原始地址和校验值准备文件。后续解包与校验仍交给 Paperclip。 */
public final class Launcher {
    private Launcher() {}

    static String title(String minecraft) {
        Package info = Launcher.class.getPackage();
        String release = info.getImplementationVersion();
        if (release == null) return "CocoHeart dev  /  Minecraft " + minecraft + "  /  Folia";
        return "CocoHeart " + release + "  /  Minecraft " + minecraft + "  /  Folia " + info.getSpecificationVersion();
    }

    public static void main(String[] args) throws IOException {
        if (java.util.Arrays.asList(args).contains("--version")) {
            if (args.length != 1) {
                System.err.println("用法 java -jar <CocoHeart 程序文件> --version");
                System.exit(2);
                return;
            }
            System.out.println(title(resource("/cocoheart-version.txt")));
            return;
        }
        if (java.util.Arrays.asList(args).contains("--diagnose")) {
            int result = Diagnosis.run(args);
            if (result != 0) System.exit(result);
            return;
        }
        boolean check = java.util.Arrays.asList(args).contains("--check");
        var console = Console.current();
        if (!check && !Boolean.getBoolean("paperclip.patchonly")) {
            console.banner(resource("/cocoheart-version.txt"), System.getProperty("cocoheart.banner", "auto"));
        }
        String[] parts = resource("/META-INF/download-context").split("\\t", -1);
        if (parts.length != 3 || !parts[2].matches("[A-Za-z0-9_.-]+[.]jar")) throw new IOException("Invalid download metadata");
        var source = URI.create(parts[1]);
        if (!"https".equalsIgnoreCase(source.getScheme())) throw new IOException("Expected HTTPS download");
        byte[] hash = HexFormat.of().parseHex(parts[0]);
        if (hash.length != 32) throw new IOException("Invalid SHA-256");
        var cache = Path.of(System.getProperty("bundlerRepoDir", ""), "cache", parts[2]);
        if (check) {
            int result = Preflight.check(cache, hash);
            if (result != 0) System.exit(result);
            return;
        }
        // 默认走 Paper 的同步区块写入。明确关闭该通道时，区块文件仍逐步确认新内容和索引。
        if (!Boolean.getBoolean("paperclip.patchonly") && System.getProperty("Paper.enable-sync-chunk-writes") == null) {
            System.setProperty("Paper.enable-sync-chunk-writes", "true");
        }
        if (Files.notExists(cache) && launchExpanded(args)) return;
        Preflight.requirePaperclipDirectory();
        if (Boolean.getBoolean("cocoheart.offline") && !valid(cache, hash)) {
            throw new IOException("Offline startup requires verified versions and libraries or a complete Mojang cache");
        }
        prepare(source, cache, hash, console);
        Main.main(args);
    }

    // 缓存已被清理时，只有程序和每一个库都与本包一致才允许复用。
    private static boolean launchExpanded(String[] args) throws IOException {
        var urls = new java.util.ArrayList<java.net.URL>();
        for (var entry : Preflight.files()) {
            if (!valid(entry.file(), entry.hash())) return false;
            urls.add(entry.file().toUri().toURL());
        }
        System.out.println("  CocoHeart verified expanded server and " + (urls.size() - 1) + " libraries");
        if (Boolean.getBoolean("paperclip.patchonly")) return true;
        String main = resource("/META-INF/main-class");
        var loader = new java.net.URLClassLoader(urls.toArray(java.net.URL[]::new), ClassLoader.getPlatformClassLoader());
        Thread.currentThread().setContextClassLoader(loader);
        try {
            Class.forName(main, true, loader).getMethod("main", String[].class).invoke(null, (Object) args);
        } catch (ReflectiveOperationException error) {
            throw new IOException("Expanded server failed to start", error);
        }
        return true;
    }

    static String resource(String name) throws IOException {
        try (var stream = Launcher.class.getResourceAsStream(name)) {
            if (stream == null) throw new IOException("Missing " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    static boolean valid(Path file, byte[] expected) throws IOException {
        if (!Files.isRegularFile(file)) return false;
        var hash = digest();
        try (InputStream input = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536];
            for (int n; (n = input.read(buffer)) >= 0;) hash.update(buffer, 0, n);
        }
        return MessageDigest.isEqual(expected, hash.digest());
    }

    static void prepare(URI address, Path file, byte[] expected, Console console) throws IOException {
        if (valid(file, expected)) return;
        Files.createDirectories(file.getParent());
        String name = file.getFileName().toString();
        Path temp = Files.createTempFile(file.getParent(), name + ".", ".part");
        System.out.println("  Downloading " + name);
        try {
            var hash = digest();
            long received;
            try (var output = Files.newOutputStream(temp)) {
                received = new Download(console, name).copy(address, output, hash);
            }
            if (!MessageDigest.isEqual(hash.digest(), expected)) throw new IOException("SHA-256 mismatch for " + name);
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            console.progress(name, received, received, true);
        } catch (IOException failure) {
            console.endLine();
            throw new IOException("CocoHeart could not prepare " + name + ". Check the connection and disk, then restart.", failure);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
