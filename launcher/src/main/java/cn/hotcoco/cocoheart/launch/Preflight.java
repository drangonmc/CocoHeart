package cn.hotcoco.cocoheart.launch;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** 只读包内清单和本地文件，不创建目录，不调用游戏入口。 */
final class Preflight {
    record Entry(String group, Path file, byte[] hash) {}

    private Preflight() {}

    static List<Entry> files() throws IOException {
        Path home = Path.of(System.getProperty("bundlerRepoDir", "")).toAbsolutePath().normalize();
        var entries = new ArrayList<Entry>();
        for (String group : List.of("versions", "libraries")) {
            Path folder = home.resolve(group);
            int start = entries.size();
            for (String line : Launcher.resource("/META-INF/" + group + ".list").lines().toList()) {
                String[] fields = line.split("\\t", -1);
                if (fields.length != 3 || !fields[0].matches("[a-fA-F0-9]{64}") || fields[2].isBlank()) {
                    throw new IOException("程序清单格式异常 " + group);
                }
                Path relative = Path.of(fields[2]);
                Path path = folder.resolve(relative).normalize();
                if (relative.isAbsolute() || !path.startsWith(folder) || path.equals(folder)) {
                    throw new IOException("清单中的路径超出目录 " + group);
                }
                entries.add(new Entry(group, path, HexFormat.of().parseHex(fields[0])));
            }
            if (entries.size() == start) throw new IOException("程序清单为空 " + group);
        }
        return entries;
    }

    private static String inspect(Path path, byte[] expected) {
        if (Files.notExists(path)) return "缺失";
        try {
            return Launcher.valid(path, expected) ? "正常" : "校验不符";
        } catch (IOException failure) {
            return "无法读取";
        }
    }

    // Paperclip 会在展开前拒绝整个工作路径中的英文感叹号。
    static void requirePaperclipDirectory() throws IOException {
        if (Path.of("").toAbsolutePath().toString().contains("!")) {
            throw new IOException("工作目录包含英文感叹号 !，无法展开程序。请在不含 ! 的目录中启动。");
        }
    }

    static int check(Path cache, byte[] hash) throws IOException {
        System.out.println(Launcher.title(Launcher.resource("/cocoheart-version.txt")) + " 启动前自检（只读）");
        Path working = Path.of("").toAbsolutePath().normalize();
        boolean usable = Files.isDirectory(working) && Files.isReadable(working) && Files.isWritable(working);
        System.out.println("Java " + Runtime.version().feature() + "，工作目录 " + working);
        System.out.println(usable ? "工作目录可读写（未试写）" : "工作目录权限不足，请检查启动账号。");
        System.out.println("程序目录 " + cache.toAbsolutePath().normalize().getParent().getParent());
        String status = inspect(cache, hash);
        System.out.println("Mojang 缓存 " + cache.getFileName() + " " + status);
        int good = 0, missing = 0, bad = 0;
        boolean server = true;
        for (Entry entry : files()) {
            String state = inspect(entry.file(), entry.hash());
            if (entry.group().equals("versions")) {
                System.out.println("已展开的服务端 " + state);
                server &= state.equals("正常");
            } else if (state.equals("正常")) {
                good++;
            } else {
                if (state.equals("缺失")) missing++;
                else bad++;
                if (missing + bad <= 3) System.out.println("  " + entry.file().getFileName() + " " + state);
            }
        }
        System.out.println("随包库正常 " + good + "，缺失 " + missing + "，异常 " + bad);
        boolean expanded = status.equals("缺失") && server && missing + bad == 0;
        if (!expanded) {
            try {
                requirePaperclipDirectory();
            } catch (IOException unsupported) {
                System.out.println(unsupported.getMessage());
                return 1;
            }
        }
        if (status.equals("正常") || expanded) {
            System.out.println(expanded ? "展开文件完整，可以直接复用。" : "缓存完整，可以在本地准备游戏文件。");
        } else {
            System.out.println(Boolean.getBoolean("cocoheart.offline")
                    ? "离线启动条件不足，请补齐并校验官方缓存。"
                    : "还需准备官方缓存。正常启动时会尝试下载，请先检查网络、剩余空间与目录权限。");
            if (server && missing + bad == 0) System.out.println("展开文件完整，已有缓存异常。请先备份并检查异常缓存。");
        }
        System.out.println("本次未下载或开服。未检查协议、世界、插件和网络，也未实际写入文件。");
        if (!usable) return 1;
        return status.equals("正常") || expanded ? 0 : 2;
    }
}
