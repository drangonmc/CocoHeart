package cn.hotcoco.cocoheart.launch;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;

/** 只使用本机测试数据，连接不断，每半秒一字节。 */
public final class SlowDownloadCheck {
    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory(Path.of(args[0]), "drip-");
        var file = root.resolve("original.jar");
        byte[] old = {6, 7, 8};
        Files.write(file, old);
        byte[] content = new byte[70];
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, content.length);
                for (byte value : content) {
                    exchange.getResponseBody().write(value);
                    exchange.getResponseBody().flush();
                    try { Thread.sleep(500); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); return; }
                }
            }
        });
        long start = System.nanoTime();
        server.start();
        boolean slow = false;
        try {
            var url = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            Launcher.prepare(url, file, MessageDigest.getInstance("SHA-256").digest(content), Console.current());
        } catch (IOException failure) {
            if (failure.getCause() == null || !failure.getCause().getMessage().contains("下载进度过慢")) throw failure;
            slow = true;
        } finally {
            server.stop(0);
        }
        boolean kept = Arrays.equals(old, Files.readAllBytes(file));
        try (var files = Files.list(root)) {
            if (files.anyMatch(p -> p.toString().endsWith(".part"))) throw new AssertionError("unexpected temporary file");
        }
        System.out.println("DRIP stopped=" + slow + " kept=" + kept + " elapsedMs=" + (System.nanoTime() - start) / 1_000_000);
        if (!slow || !kept) throw new AssertionError("slow connection completed");
    }
}
