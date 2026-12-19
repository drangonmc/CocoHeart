package cn.hotcoco.cocoheart.status;

import java.nio.file.Files;
import java.nio.file.Path;

public final class StatusCheck {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("status check");
    }

    private static void reject(String body) {
        try {
            Settings.parse(body);
            throw new AssertionError("unsafe configuration " + body);
        } catch (IllegalArgumentException expected) {
            check(!expected.getMessage().isBlank());
        }
    }

    public static void main(String[] args) throws Exception {
        String sample = """
                language: auto
                report-limit: 3
                world-defaults:
                  ping-bar: true
                  region-details: false
                worlds:
                  "trial:moon.one":
                    ping-bar: false
                    region-details: true
                  "trial:two":
                    ping-bar: default
                """;
        var parsed = Settings.parse(sample);
        check(!parsed.forWorld("trial:moon.one").pingBar() && parsed.forWorld("trial:moon.one").regionDetails());
        check(parsed.forWorld("trial:two").pingBar() && !parsed.forWorld("trial:two").regionDetails());
        check(parsed.forWorld("other:two").pingBar() && parsed.limit() == 3);
        check(parsed.chinese("zh") && !parsed.chinese("en"));
        check(!Settings.parse(sample.replace("auto", "en")).chinese("zh"));
        for (var invalid : new String[] {sample.replace("limit: 3", "limit: -1"), sample.replace("limit: 3", "limit: 11"),
                sample.replace("auto", "es"), sample.replace("ping-bar: true", "ping-bar: abc"),
                sample + "extra: unknown", sample + "language: en", sample.replace("moon.one", "Bad"),
                sample.replace("ping-bar: true", "ping-bar: default"), sample.replace("ping-bar: default", "ping-bar: null"),
                sample.replace("  region-details: false", "  region-details: true\n  region-details: false"),
                sample.replace("language: auto", "language: [bad"), ""}) reject(invalid);
        Path tmp = Files.createTempFile(Path.of("."), "too-large-", ".yml");
        Files.write(tmp, new byte[262145]);
        try {
            Settings.read(tmp);
            throw new AssertionError("size");
        } catch (java.io.IOException expected) { check(Files.size(tmp) == 262145); }
        long[] data = new long[100];
        for (int i = 0; i < 100; i++) data[i] = (100L - i) * 1_000_000L;
        var numbers = RegionNumbers.from(19.5, data);
        check(numbers.p95Ms() == 95 && numbers.p99Ms() == 99 && numbers.maxMs() == 100 && numbers.averageMs() == 50.5);
        check(data[0] == 100_000_000 && numbers.count() == 100);
        check(RegionNumbers.from(20, new long[] {2000000}).p99Ms() == 2);
        check(RegionNumbers.from(20, new long[0]) == null && RegionNumbers.from(Double.NaN, data) == null);
        check(RegionNumbers.from(20, new long[] {-5}) == null);
        System.out.println("STATUS_SETTINGS_OK bad=12 oversized=true immutable=true samples=100");
    }
}
