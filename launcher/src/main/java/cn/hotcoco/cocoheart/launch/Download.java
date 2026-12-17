package cn.hotcoco.cocoheart.launch;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/** 一次启动内断开时从已写入的位置续传。无分段支持时只接受从头开始的完整响应。 */
final class Download {
    private static final long PART = 8L * 1024 * 1024;
    private static final Pattern RANGE = Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)");
    private final Console console;
    private final String name;
    private long total = -1;
    private long received;
    private long nextTime;
    private long milestone;

    Download(Console console, String name) {
        this.console = console;
        this.name = name;
    }

    long copy(URI address, OutputStream output, MessageDigest hash) throws IOException {
        int retries = 0;
        while (true) {
            long start = received;
            var request = (HttpURLConnection) address.toURL().openConnection();
            request.setConnectTimeout(20000);
            request.setReadTimeout(60000);
            request.setRequestProperty("Accept-Encoding", "identity");
            request.setRequestProperty("Range", "bytes=" + start + "-" + (start + PART - 1));
            boolean reuse = false;
            try {
                int response;
                try {
                    response = request.getResponseCode();
                    if (response >= 500 && response <= 599) throw new IOException("Server response " + response);
                } catch (IOException error) {
                    if (retries++ >= 2) throw error;
                    console.endLine();
                    System.out.println("  Retrying " + name + " at byte " + received);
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
                    throw new IOException("Unexpected response " + response + " at byte " + start);
                }
                if (nextTime == 0) {
                    console.progress(name, 0, total, false);
                    nextTime = System.nanoTime() + 120_000_000L;
                }
                try (var input = request.getInputStream()) {
                    byte[] data = new byte[65536];
                    while (true) {
                        int size;
                        try {
                            size = input.read(data);
                            if (size < 0 && end >= 0 && received < end) throw new IOException("Download interrupted");
                        } catch (IOException failure) {
                            if (response != 206 || retries++ >= 2) throw failure;
                            console.endLine();
                            System.out.println("  Retrying " + name + " at byte " + received);
                            break;
                        }
                        if (size < 0) { reuse = true; break; }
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
            } finally {
                if (!reuse) request.disconnect();
            }
        }
    }
}
