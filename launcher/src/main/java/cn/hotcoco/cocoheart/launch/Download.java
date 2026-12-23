package cn.hotcoco.cocoheart.launch;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.SocketTimeoutException;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/** 一次启动内断开时从已写入的位置续传。无分段支持时只接受从头开始的完整响应。 */
final class Download {
    private static final long PART = 8L * 1024 * 1024;
    private static final Pattern RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)");
    private final Console console;
    private static final int IDLE_MILLIS = 15_000;
    private static final long WINDOW_NANOS = 30_000_000_000L;
    private final int idleMillis;
    private final String name;
    private long total = -1;
    private long received;
    private long nextTime;
    private long milestone;

    Download(Console console, String name) {
        this(console, name, IDLE_MILLIS);
    }

    Download(Console console, String name, int idleMillis) {
        this.idleMillis = idleMillis;
        this.console = console;
        this.name = name;
    }

    // 屏蔽单次小包和短暂停顿。只有一整个观察期几乎没有前进才停下。
    static boolean stalled(long nanos, long bytes) {
        return nanos >= WINDOW_NANOS && bytes < 1024;
    }

    private void retry(IOException failure) {
        console.endLine();
        System.out.println("  Retrying " + name + " at byte " + received + "，原因 " + failure.getMessage());
    }

    private static IOException responseError(int status, long offset) {
        String reason = switch (status) {
            case 403 -> "下载请求被拒绝，请检查网络或使用已校验的官方缓存";
            case 404 -> "官方文件不存在，请核对服务端版本";
            case 429 -> "请求过于频繁，请稍后重试";
            default -> "下载响应异常，已接收 " + offset + " 字节";
        };
        return new IOException("HTTP " + status + " " + reason);
    }

    long copy(URI address, OutputStream output, MessageDigest hash) throws IOException {
        int retries = 0;
        while (true) {
            long start = received;
            var request = (HttpURLConnection) address.toURL().openConnection();
            request.setConnectTimeout(20000);
            request.setReadTimeout(idleMillis);
            request.setRequestProperty("Accept-Encoding", "identity");
            request.setRequestProperty("Range", "bytes=" + start + "-" + (start + PART - 1));
            boolean responseComplete = false;
            try {
                int response;
                try {
                    response = request.getResponseCode();
                    if (response >= 500 && response <= 599) throw new IOException("Server response " + response);
                } catch (IOException error) {
                    if (retries++ >= 2) throw error;
                    retry(error);
                    continue;
                }
                long end;
                if (response == 206) {
                    var range = RANGE.matcher(request.getHeaderField("Content-Range") == null
                            ? "" : request.getHeaderField("Content-Range"));
                    if (!range.matches() || Long.parseLong(range.group(1)) != start) throw new IOException("Unexpected range");
                    end = Long.parseLong(range.group(2)) + 1;
                    long length = Long.parseLong(range.group(3));
                    if (end != Math.min(start + PART, length) || end <= start || total >= 0 && length != total) {
                        throw new IOException("Inconsistent range");
                    }
                    total = length;
                } else if (response == 200 && start == 0) {
                    total = request.getContentLengthLong();
                    end = total;
                } else {
                    throw responseError(response, start);
                }
                if (nextTime == 0) {
                    console.progress(name, 0, total, false);
                    nextTime = System.nanoTime() + 120_000_000L;
                }
                try (var input = request.getInputStream()) {
                    long windowStart = System.nanoTime();
                    long position = received;
                    byte[] data = new byte[65536];
                    while (true) {
                        int size;
                        try {
                            size = input.read(data);
                            long elapsed = System.nanoTime() - windowStart;
                            if (size >= 0 && (end < 0 || received + size < end)) {
                                if (stalled(elapsed, received + size - position)) {
                                    throw new IOException("下载进度过慢，30 秒内收到不足 1 KiB");
                                }
                                if (elapsed >= WINDOW_NANOS) {
                                    windowStart = System.nanoTime();
                                    position = received + size;
                                }
                            }
                            if (size < 0 && end >= 0 && received < end) throw new IOException("Download interrupted");
                        } catch (IOException failure) {
                            IOException reason = failure instanceof SocketTimeoutException
                                    ? new IOException("下载等待超时，未收到新的数据", failure) : failure;
                            if (response != 206 || retries++ >= 2) throw reason;
                            retry(reason);
                            break;
                        }
                        if (size < 0) { responseComplete = true; break; }
                        if (end >= 0 && received + size > end) throw new IOException("More data than advertised");
                        output.write(data, 0, size);
                        hash.update(data, 0, size);
                        received += size;
                        long now = System.nanoTime();
                        long step = total > 0 ? (long) (received * 10.0 / total) : (received >> 23);
                        if (console.live() ? now >= nextTime : step > milestone && (total <= 0 || step < 10)) {
                            console.progress(name, received, total, false);
                            nextTime = now + 120_000_000L;
                            milestone = step;
                        }
                    }
                }
                if (total < 0 || received == total) return received;
                // 只有完整收到一段才给下一段新的重试机会。半截响应不能无限续期。
                if (responseComplete) retries = 0;
            } finally {
                if (!responseComplete) request.disconnect();
            }
        }
    }
}
