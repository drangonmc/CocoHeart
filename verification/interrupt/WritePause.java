package cn.hotcoco.cocoheart.verify;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/** 仅由中断试验在临时目录编译。只拦在指定熔炉试验的玩家临时文件上。 */
public final class WritePause {
    private WritePause() {}

    private static boolean matches(Path file, String point) {
        return point.equals(System.getProperty("trial.writePoint"))
                && "recipe-player".equals(System.getProperty("cocoheart.items"))
                && file.getParent().endsWith(Path.of("cocoheart_trial_items", "players", "data"))
                && file.getFileName().toString().startsWith(".cocoheart-")
                && Thread.currentThread().getName().startsWith("Folia Region Scheduler Thread")
                && Files.isRegularFile(Path.of("recipe.trial"));
    }

    public static OutputStream watch(Path file, OutputStream stream) {
        if (!matches(file, "partial")) return stream;
        return new FilterOutputStream(stream) {
            @Override
            public void write(byte[] bytes, int off, int len) throws IOException {
                if (len < 2) throw new IOException("missing compressed block");
                out.write(bytes, off, len / 2);
                out.flush();
                pause(file, "partial");
                throw new IOException("unexpected continuation");
            }
        };
    }

    public static void pause(Path file, String point) throws IOException {
        if (!matches(file, point)) return;
        System.out.println("TRIAL_WRITE_POINT " + point + " " + file.getFileName());
        System.out.flush();
        try {
            Thread.sleep(20000);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
        throw new IOException("test controller timeout");
    }
}
