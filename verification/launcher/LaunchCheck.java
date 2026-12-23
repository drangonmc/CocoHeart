package cn.hotcoco.cocoheart.launch;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/** 在回环地址模拟有总长、无总长、中断和校验错误。不修改服务端中的下载地址。 */
public final class LaunchCheck {
    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory(Path.of(args[0]), "launch-test-");
        var file = root.resolve("sample.jar");
        byte[] body = new byte[1024 * 1024];
        Arrays.fill(body, (byte) 37);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(body);
        var calls = new AtomicInteger();
        var parts = new AtomicInteger();
        var down = new AtomicInteger();
        var partialRanges = new java.util.concurrent.CopyOnWriteArrayList<String>();
        byte[] payload = new byte[8 * 1024 * 1024 + 321];
        Arrays.fill(payload, 0, payload.length - 321, (byte) 44);
        Arrays.fill(payload, payload.length - 321, payload.length, (byte) 91);
        var resumes = new AtomicInteger();
        var busy = new AtomicInteger();
        var idle = new AtomicInteger();
        var rejected = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            try (exchange) {
                if (path.equals("/partial")) {
                    // 只发 16 KiB 就中断。由测试主线程核对实际收到的请求，避免把回调报错当成预期断流。
                    int offset = partialRanges.size() * 16384;
                    partialRanges.add(exchange.getRequestHeaders().getFirst("Range"));
                    exchange.getResponseHeaders().set("Content-Range", "bytes " + offset + "-" + (body.length - 1) + "/" + body.length);
                    exchange.sendResponseHeaders(206, body.length - offset);
                    exchange.getResponseBody().write(body, offset, 16384);
                    exchange.getResponseBody().flush();
                    return;
                }
                if (path.equals("/permanent")) {
                    down.incrementAndGet();
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                if (path.equals("/parts")) {
                    // 第一段先遇两次临时中断，完整收到后，第二段首个请求也需要重试一次。
                    int attempt = parts.incrementAndGet();
                    if (attempt <= 2 || attempt == 4) {
                        exchange.sendResponseHeaders(503, -1);
                        return;
                    }
                    int offset = attempt == 3 ? 0 : 8 * 1024 * 1024;
                    int size = Math.min(8 * 1024 * 1024, payload.length - offset);
                    require(exchange.getRequestHeaders().getFirst("Range").startsWith("bytes=" + offset + "-"), "offset");
                    exchange.getResponseHeaders().set("Content-Range",
                            "bytes " + offset + "-" + (offset + size - 1) + "/" + payload.length);
                    exchange.sendResponseHeaders(206, size);
                    exchange.getResponseBody().write(payload, offset, size);
                    return;
                }
                if (path.startsWith("/status/")) {
                    rejected.incrementAndGet();
                    exchange.sendResponseHeaders(Integer.parseInt(path.substring(8)), -1);
                    return;
                }
                if (path.equals("/idle")) {
                    int offset = idle.getAndIncrement() == 0 ? 0 : 4096;
                    require(exchange.getRequestHeaders().getFirst("Range").startsWith("bytes=" + offset + "-"), "idle offset");
                    exchange.getResponseHeaders().set("Content-Range", "bytes " + offset + "-" + (body.length - 1) + "/" + body.length);
                    exchange.sendResponseHeaders(206, body.length - offset);
                    if (offset == 0) {
                        exchange.getResponseBody().write(body, 0, 4096);
                        exchange.getResponseBody().flush();
                        try { Thread.sleep(750); }
                        catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
                    } else {
                        exchange.getResponseBody().write(body, offset, body.length - offset);
                    }
                    return;
                }
                if (path.equals("/busy") && busy.getAndIncrement() == 0) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                if (path.startsWith("/range")) {
                    String header = exchange.getRequestHeaders().getFirst("Range");
                    int start = Integer.parseInt(header.substring(6, header.indexOf('-')));
                    if (start == 8200) resumes.incrementAndGet();
                    String range = (path.equals("/range-bad") ? start + 1 : start) + "-" + (body.length - 1);
                    exchange.getResponseHeaders().set("Content-Range", "bytes " + range + "/" + body.length);
                    exchange.sendResponseHeaders(206, body.length - start);
                    exchange.getResponseBody().write(body, start, start == 0 ? 8200 : body.length - start);
                    return;
                }
                exchange.sendResponseHeaders(200, path.equals("/stream") ? 0 : body.length);
                exchange.getResponseBody().write(body, 0, path.equals("/short") ? 8200 : body.length);
            }
        });
        server.start();
        try {
            var url = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var log = new ByteArrayOutputStream();
            var stream = new PrintStream(log, true, StandardCharsets.UTF_8);
            var plain = new Console(stream, false, false, 80);
            Launcher.prepare(url.resolve("/good"), file, digest, plain);
            String first = log.toString(StandardCharsets.UTF_8);
            require(first.matches("(?s).* [45][0-9]% .*") && first.contains("100%") && first.contains("OK")
                    && !first.contains("\033") && first.lines().count() <= 11, "redirected output");
            Launcher.prepare(url.resolve("/good"), file, digest, plain);
            require(calls.get() == 1 && first.equals(log.toString(StandardCharsets.UTF_8)), "cache");
            var retry = root.resolve("retry.jar");
            Launcher.prepare(url.resolve("/busy"), retry, digest, plain);
            require(busy.get() == 2 && Arrays.equals(body, Files.readAllBytes(retry)), "503 retry");
            Files.delete(retry);
            for (String path : new String[]{"/short", "/wrong", "/range-bad"}) {
                log.reset();
                byte[] before = {1, 2, 3};
                Files.write(file, before);
                try {
                    Launcher.prepare(url.resolve(path), file, path.equals("/wrong") ? new byte[32] : digest, plain);
                    throw new AssertionError("accepted broken download");
                } catch (IOException expected) {
                    require(!log.toString(StandardCharsets.UTF_8).contains("100%")
                            && Arrays.equals(before, Files.readAllBytes(file)), "old cache");
                }
                try (var files = Files.list(root)) {
                    require(files.noneMatch(p -> p.toString().endsWith(".part")), "temporary file left over");
                }
            }
            log.reset();
            Launcher.prepare(url.resolve("/range"), file, digest, plain);
            require(resumes.get() == 1 && Arrays.equals(body, Files.readAllBytes(file)), "resume offset");
            Files.write(file, new byte[]{7});
            log.reset();
            Launcher.prepare(url.resolve("/stream"), file, digest, plain);
            String unknown = log.toString(StandardCharsets.UTF_8);
            require(unknown.indexOf("%") == unknown.lastIndexOf("%"), "unknown total");
            require(unknown.contains("100%") && Arrays.equals(body, Files.readAllBytes(file)), "retry");
            log.reset();
            var live = new Console(stream, true, true, 80);
            live.banner("26.3", "auto");
            live.progress("mojang_26.3.jar", 39583744L, 62285461L, false);
            String frame = log.toString(StandardCharsets.UTF_8);
            require(frame.contains("\033[48;2;") && frame.contains("\r") && frame.contains("63%"), "live");
            Files.writeString(root.resolve("frame.ansi"), frame);
            log.reset();
            live.progress("sample.jar", 100, 100, false);
            require(log.toString().contains("99%"), "premature completion");
            log.reset();
            new Console(stream, true, false, 50).banner("26.3", "auto");
            require(log.toString().lines().count() == 1, "compact");
            log.reset();
            plain.banner("26.3", "off");
            require(log.size() == 0, "off");
            require(!Download.stalled(29_999_999_999L, 0) && Download.stalled(30_000_000_000L, 1023)
                    && !Download.stalled(30_000_000_000L, 1024), "progress window");
            var resumed = new ByteArrayOutputStream();
            var checksum = MessageDigest.getInstance("SHA-256");
            new Download(plain, "idle", 500).copy(url.resolve("/idle"), resumed, checksum);
            require(idle.get() == 2 && Arrays.equals(body, resumed.toByteArray())
                    && MessageDigest.isEqual(checksum.digest(), digest), "timeout resume");
            for (int status : new int[]{403, 404, 429}) {
                Files.write(file, new byte[]{17});
                try {
                    Launcher.prepare(url.resolve("/status/" + status), file, digest, plain);
                    throw new AssertionError("accepted error " + status);
                } catch (IOException expected) {
                    require(expected.getCause().getMessage().contains("HTTP " + status)
                            && Arrays.equals(Files.readAllBytes(file), new byte[]{17}), "rejected status");
                }
            }
            require(rejected.get() == 3, "unexpected retries");
            var permanent = root.resolve("offline.jar");
            try {
                Launcher.prepare(url.resolve("/permanent"), permanent, digest, plain);
                throw new AssertionError("permanent failure accepted");
            } catch (IOException expected) {
                require(down.get() == 3 && !Files.exists(permanent), "retry limit");
            }
            var interrupted = root.resolve("interrupted.jar");
            byte[] untouched = {12, 34, 56};
            Files.write(interrupted, untouched);
            try {
                Launcher.prepare(url.resolve("/partial"), interrupted, digest, plain);
                throw new AssertionError("partial response accepted");
            } catch (IOException expected) {
                require(partialRanges.size() == 3 && Arrays.equals(untouched, Files.readAllBytes(interrupted)), "partial limit");
                for (int i = 0; i < partialRanges.size(); i++) {
                    int offset = i * 16384;
                    require(("bytes=" + offset + "-" + (offset + 8 * 1024 * 1024 - 1)).equals(partialRanges.get(i)),
                            "partial offset " + i);
                }
                var cause = expected.getCause();
                require(cause instanceof java.io.EOFException || "Premature EOF".equals(cause.getMessage())
                        || "Download interrupted".equals(cause.getMessage()), "partial response cause " + cause);
            }
            var split = root.resolve("split.jar");
            Launcher.prepare(url.resolve("/parts"), split, MessageDigest.getInstance("SHA-256").digest(payload), plain);
            require(parts.get() == 5 && Arrays.equals(payload, Files.readAllBytes(split)), "per-part retries");
            System.out.println("RETRY_WINDOWS_OK complete=2 interrupted=3 permanent=3 partial=3");
            System.out.println("PROGRESS_OK resumed=4096 rejected=403,404,429");
            System.out.println("LAUNCH_OK cached=1 bad=3 retry=1 resume=8200 live=true path=" + root);
        } finally {
            server.stop(0);
        }
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
}
