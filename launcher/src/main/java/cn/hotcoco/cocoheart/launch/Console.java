package cn.hotcoco.cocoheart.launch;

import java.io.PrintStream;
import java.util.Locale;
import java.util.Map;

/** 控制台只负责显示。非交互日志不写回车动画或转义序列。 */
final class Console {
    private static final String RESET = "\033[0m";
    private static final Map<Character, String[]> FONT = Map.of(
            'C', new String[]{"01111", "11000", "11000", "11000", "11000", "01111"},
            'O', new String[]{"01110", "11011", "11011", "11011", "11011", "01110"},
            'H', new String[]{"11011", "11011", "11111", "11011", "11011", "11011"},
            'E', new String[]{"11111", "11000", "11110", "11000", "11000", "11111"},
            'A', new String[]{"01110", "11011", "11011", "11111", "11011", "11011"},
            'R', new String[]{"11110", "11011", "11011", "11110", "11011", "11011"},
            'T', new String[]{"11111", "11111", "01110", "01110", "01110", "01110"}
    );
    private static final String[] CREAM = {"fff9e9", "fff0d8", "ffeac6", "ffdfb6", "ffd3a4", "ffc184"};
    private final PrintStream out;
    private final boolean live;
    private final boolean color;
    private final int columns;
    private int lastLength;

    static Console current() {
        var terminal = System.console();
        boolean tty = terminal != null && terminal.isTerminal() && !"dumb".equals(System.getenv("TERM"))
                && Boolean.parseBoolean(System.getProperty("terminal.jline", "true"));
        boolean color = Boolean.parseBoolean(System.getProperty("terminal.ansi", "true"))
                && System.getenv("NO_COLOR") == null && !"linux".equalsIgnoreCase(System.getenv("TERM"))
                && (System.getenv("WT_SESSION") != null || System.getenv("COLORTERM") != null
                    || "color".equals(System.getProperty("cocoheart.banner")))
                && (tty || "color".equals(System.getProperty("cocoheart.banner")));
        int width = 80;
        try {
            width = Integer.parseInt(System.getenv().getOrDefault("COLUMNS", "80"));
        } catch (NumberFormatException ignored) {
            // 无有效列数时沿用常见的 80 列。
        }
        return new Console(System.out, tty, color, width);
    }

    Console(PrintStream out, boolean live, boolean color, int columns) {
        this.out = out;
        this.live = live;
        this.color = color;
        this.columns = columns;
    }

    private static String ink(String rgb) {
        int value = Integer.parseInt(rgb, 16);
        return "\033[48;2;" + (value >> 16) + ";" + (value >> 8 & 255) + ";" + (value & 255) + "m ";
    }

    void banner(String version, String mode) {
        if ("off".equals(mode)) return;
        String label = "CocoHeart  /  Minecraft " + version + "  /  Folia";
        if ("compact".equals(mode) || columns < 66) {
            out.println(label);
            return;
        }
        boolean paint = color && !"plain".equals(mode);
        String previous = "";
        out.println();
        for (int y = 0; y <= 6; y++) {
            StringBuilder pixels = new StringBuilder();
            if (y < 6) {
                for (char c : "COCOHEART".toCharArray()) pixels.append(FONT.get(c)[y]).append("00");
            }
            String row = pixels.toString();
            StringBuilder line = new StringBuilder("  ");
            for (int x = 0; x < Math.max(row.length(), previous.length()); x++) {
                if (x < row.length() && row.charAt(x) == '1') {
                    line.append(paint ? ink(CREAM[y]) : "#");
                } else if (x > 0 && x <= previous.length() && previous.charAt(x - 1) == '1') {
                    line.append(paint ? ink("754034") : ".");
                } else {
                    line.append(paint ? RESET + " " : " ");
                }
            }
            out.println(line + (paint ? RESET : ""));
            previous = row;
        }
        out.println("  " + label + "\n");
    }

    boolean live() {
        return live;
    }

    void progress(String name, long bytes, long total, boolean done) {
        int percent = done ? 100 : total <= 0 ? -1 : (int) Math.min(99, bytes * 100.0 / total);
        int width = columns < 74 ? 10 : 20;
        int filled = percent < 0 ? 0 : percent * width / 100;
        String bar = percent < 0 ? "" : "[" + "#".repeat(filled) + "-".repeat(width - filled) + "] " + percent + "% ";
        String size = String.format(Locale.ROOT, "%.1f", bytes / 1048576.0);
        if (total > 0 && columns >= 74) size += String.format(Locale.ROOT, "/%.1f", total / 1048576.0);
        String prefix = columns < 60 ? "" : "  " + name + "  ";
        String line = prefix + bar + size + " MiB" + (done ? "  OK" : "");
        if (live) {
            out.print("\r" + line + " ".repeat(Math.max(0, lastLength - line.length())));
            out.flush();
            lastLength = line.length();
            if (done) endLine();
        } else {
            out.println(line);
        }
    }

    void endLine() {
        if (lastLength > 0) out.println();
        lastLength = 0;
    }
}
