package cn.hotcoco.cocoheart.verify;

import com.google.gson.JsonIOException;
import com.google.gson.JsonObject;
import com.google.gson.JsonElement;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.stats.ServerStatsCounter;

/** 在正式统计写入方法中拒绝一次转换。只使用临时目录中的自建文件。 */
public final class StatFileCheck {
    private static final class Counter extends ServerStatsCounter {
        private int value;

        private Counter(Path path) {
            super(null, path);
        }

        @Override
        protected JsonElement toJson() {
            if (value < 0) throw new JsonIOException("expected test refusal");
            var data = new JsonObject();
            data.addProperty("trial", value);
            return data;
        }
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        var output = System.out;
        var errors = System.err;
        Bootstrap.bootStrap();
        System.setOut(output);
        System.setErr(errors);
        var file = Files.createTempDirectory(Path.of("."), "stats-check-").resolve("sample.json");
        var counter = new Counter(file);
        counter.value = 23;
        counter.save();
        byte[] first = Files.readAllBytes(file);
        if (!Files.readString(file).contains("23")) throw new AssertionError("seed");
        System.out.println("STATS_BEFORE_REFUSAL bytes=" + first.length);
        counter.value = -1;
        counter.save();
        System.out.println("STATS_AFTER_REFUSAL bytes=" + Files.size(file));
        if (!java.util.Arrays.equals(first, Files.readAllBytes(file))) throw new AssertionError("previous statistics were lost");
        counter.value = 49;
        counter.save();
        if (!Files.readString(file).contains("49")) throw new AssertionError("retry");
        try (var files = Files.list(file.getParent())) {
            if (files.count() != 1) throw new AssertionError("temporary file leaked");
        }
        System.out.println("STAT_FILE_OK");
    }
}
