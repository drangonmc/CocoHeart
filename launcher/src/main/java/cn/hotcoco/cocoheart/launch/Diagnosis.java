package cn.hotcoco.cocoheart.launch;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.EnumMap;
import java.util.Locale;
import java.util.regex.Pattern;

/** 离线读取一份本地日志。输出只来自固定说明和数值，绝不回显原文、玩家、路径或插件参数。 */
final class Diagnosis {
    private static final int LIMIT = 8 * 1024 * 1024;
    private static final Pattern HEADER = Pattern.compile(
            "^\\[(\\d\\d:\\d\\d:\\d\\d)(?:\\] \\[[^\\]\\r\\n]{1,256}/| )(INFO|WARN|ERROR|FATAL)\\]: (.*)$");
    // 原版有时隐藏记录器，Paper 控制台与文件也可能显示短名或全名。只识别已知来源。
    private static final Pattern SOURCE = Pattern.compile(
            "^\\[(?:cn\\.hotcoco\\.cocoheart\\.[\\w.$]{1,160}|(?:io\\.papermc\\.paper\\.threadedregions\\.)?RegionShutdownThread"
            + "|(?:ca\\.spottedleaf\\.moonrise\\.patches\\.chunk_system\\.scheduling\\.)?ChunkHolderManager"
            + "|net\\.minecraft\\.world\\.level\\.block\\.entity\\.BlockEntity)\\] ");
    private static final Pattern SERVER = Pattern.compile(
            "^\\[(?:net\\.minecraft\\.server\\.(?:dedicated\\.DedicatedServer|MinecraftServer)"
            + "|(?:io\\.papermc\\.paper\\.threadedregions\\.)?RegionShutdownThread)\\] ");
    private static final Pattern SHUTDOWN_PLAYERS = Pattern.compile("^CocoHeart: failed to save [0-9]+ players at shutdown\\b");
    private static final Pattern DELAY = Pattern.compile("has not responded in ([0-9]{1,6}(?:\\.[0-9]{1,12})?)s");
    private static final Pattern PROBLEM = Pattern.compile(
            "^(?:Caused by: )?[A-Za-z0-9_.$]{1,240}(?:Exception|Error|Failure): (.*)$");

    private enum Issue {
        CONTENT("旧世界内容需要核对", "保留整套升级前备份。核对旧版方块、物品和实体定义及区块文件，不要保存缺项世界或自动重启。"),
        IMPORT("旧世界导入未完成", "保留原目录及归档。先核对重复维度、上次中断标记和剩余空间，不要合并或删除文件。"),
        ITEMS("物品恢复未完成", "保留整个世界、玩家档和恢复记录。检查核对目录能否写入，切勿清空账本。"),
        LISTS("名单读取失败", "从同一次停机备份核对管理员、白名单和封禁文件，不要用空名单覆盖。"),
        PLAYER("玩家存档尚未确认", "检查磁盘容量、玩家目录和交易凭据。核实最后一次成功保存，避免重复补物。"),
        WORLD("世界保存出现异常", "保留主档、旧档及所有恢复文件。核实磁盘空间、权限和备份时间。"),
        TRADE("交易资料需要核对", "暂停相关交易，核对同一时点的玩家、货物、账本和配套文件。"),
        PROTECTION("容器保护暂不可用", "检查保护插件的启用状态和规则登记。不要关闭保护来放行操作。"),
        STALL("地区或服务器长时间未响应", "按告警时间核对当地活动和磁盘等待，保留同一时段的性能记录。"),
        CRASH("启动或运行异常中止", "保留崩溃报告及上一次可用备份，检查最早出现的原因。"),
        OTHER("另有未分类错误", "在本机查看对应时间附近的原始错误。对外分享前先检查隐私信息。");

        final String title;
        final String action;
        Issue(String title, String action) {
            this.title = title;
            this.action = action;
        }
    }

    private static final class Count {
        int lines;
        String last = "";
    }

    private final EnumMap<Issue, Count> issues = new EnumMap<>(Issue.class);
    private String time = "";
    private boolean ready;
    private boolean saved;
    private boolean partial;
    private boolean readingBlockErrors;
    private double longest;

    static int run(String[] args) {
        if (args.length > 2 || !args[0].equals("--diagnose")
                || args.length == 2 && (args[1].isBlank() || args[1].startsWith("--"))) {
            System.err.println("用法 java -jar <CocoHeart 程序文件> --diagnose [本地日志文件]");
            return 1;
        }
        var report = new Diagnosis();
        try {
            Path file = args.length == 1 ? Path.of("logs", "latest.log") : Path.of(args[1]);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                System.out.println("没有可读的普通日志文件。请指定本机未压缩的日志，默认读取 logs/latest.log。");
                return 2;
            }
            report.read(file);
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            System.err.println("读取日志失败。请检查文件、访问权限和是否正在轮换，再使用一份本地副本。");
            return 1;
        }
        return report.print();
    }

    private void read(Path file) throws IOException {
        try (var channel = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            long size = channel.size();
            partial = size > LIMIT;
            var data = ByteBuffer.allocate((int)Math.min(size, LIMIT));
            channel.position(size - data.capacity());
            while (data.hasRemaining()) {
                if (channel.read(data) <= 0) throw new IOException("incomplete log");
            }
            String text = new String(data.array(), StandardCharsets.UTF_8);
            if (partial) {
                int first = text.indexOf('\n');
                text = first < 0 ? "" : text.substring(first + 1);
            }
            text.lines().forEach(this::line);
        }
    }

    private void line(String raw) {
        if (raw.length() > 16384) {
            partial = true;
            readingBlockErrors = false;
            return;
        }
        var header = HEADER.matcher(raw);
        if (header.matches()) {
            time = header.group(1);
            String level = header.group(2);
            String message = header.group(3);
            readingBlockErrors = false;
            if (level.equals("INFO")) {
                // 只认服务器自身发出的开始和结束记录，避免插件的同名文本充当保存凭据。
                message = SERVER.matcher(message).replaceFirst("");
                if (message.startsWith("Starting minecraft server version ")) {
                    // 同一个文件可能追加了多次开服，不能把前一次关服当成本次保存凭据。
                    ready = saved = false;
                } else if (message.startsWith("Done (") && message.contains(")!")) {
                    ready = true;
                    saved = false;
                } else if (message.equals("Saved all worlds")) {
                    saved = true;
                }
                return;
            }
            // 看门狗的来源名本身也是判定条件，不能统一去掉任意方括号内容。
            var source = SOURCE.matcher(message);
            if (source.find()) message = message.substring(source.end());
            readingBlockErrors = message.equals("Serialization errors:");
            if (!classify(message) && !level.equals("WARN")) mark(Issue.OTHER);
        } else {
            // 旧日志的物品解码失败写在下一行，没有独立的时间戳和等级。
            if (readingBlockErrors && raw.contains(" // net.minecraft.world.level.block.entity.")
                    && raw.contains(": Failed to decode value ") && raw.contains("Unknown registry key in ResourceKey[")
                    && raw.contains(" / minecraft:item]")) {
                mark(Issue.CONTENT);
                return;
            }
            var error = PROBLEM.matcher(raw);
            if (error.matches()) classify(error.group(1));
        }
    }

    private void mark(Issue issue) {
        var record = issues.computeIfAbsent(issue, k -> new Count());
        record.lines++;
        record.last = time;
    }

    private boolean classify(String message) {
        Issue issue;
        if (message.startsWith("CocoHeart: legacy content check stopped")
                || message.startsWith("Recoverable errors when loading section") && message.contains("Unknown registry key")) {
            issue = Issue.CONTENT;
        } else if (message.startsWith("CocoHeart: legacy import") || message.startsWith("Failed to migrate world storage")) {
            issue = Issue.IMPORT;
        } else if (message.startsWith("CocoHeart: item recovery incomplete")
                || message.startsWith("CocoHeart: keep the item checkpoint")
                || message.startsWith("CocoHeart: incomplete final inventory write")) {
            issue = Issue.ITEMS;
        } else if (message.startsWith("CocoHeart: invalid user list")) {
            issue = Issue.LISTS;
        } else if (message.startsWith("CocoHeart: failed to save player data")
                || SHUTDOWN_PLAYERS.matcher(message).find()
                || message.startsWith("CocoHeart: player save unconfirmed")
                || message.startsWith("CocoHeart: unresolved logout")
                || message.startsWith("CocoHeart: cannot schedule player save")) {
            issue = Issue.PLAYER;
        } else if (message.startsWith("CocoHeart: shutdown incomplete") || message.startsWith("CocoHeart: level.dat was not saved")
                || message.startsWith("CocoHeart: one or more worlds failed to save")
                || message.startsWith("CocoHeart: global world data save failed")
                || message.startsWith("CocoHeart: failed to flush unloaded chunks")
                || message.startsWith("CocoHeart: world data save failed") || message.startsWith("CocoHeart: unsaved ")
                || message.startsWith("CocoHeart: could not replace ") || message.startsWith("CocoHeart: chunk ")) {
            issue = Issue.WORLD;
        } else if (message.startsWith("CocoHeart: trade checkpoint") || message.startsWith("CocoHeart: unreadable trade")
                || message.startsWith("Trade checkpoint ") || message.startsWith("Missing trade checkpoint")
                || message.startsWith("Multiple pending deposits") || message.startsWith("Previous deposit ")
                || message.startsWith("CocoHeart: invalid stored item") || message.startsWith("CocoHeart: missing or inconsistent offer")) {
            issue = Issue.TRADE;
        } else if (message.startsWith("CocoHeart: container protection unavailable")) {
            issue = Issue.PROTECTION;
        } else if (message.startsWith("Failed to start the minecraft server")
                || message.startsWith("Encountered an unexpected exception") || message.startsWith("This crash report has been saved")) {
            issue = Issue.CRASH;
        } else if (message.contains("FoliaWatchdogThread") && message.contains("has not responded in ")) {
            issue = Issue.STALL;
            var delay = DELAY.matcher(message);
            if (delay.find()) longest = Math.max(longest, Double.parseDouble(delay.group(1)));
        } else {
            return false;
        }
        mark(issue);
        return true;
    }

    private int print() {
        System.out.println("CocoHeart 本地日志诊断 · 只读");
        if (partial) System.out.println("记录不完整。分析范围最多为文件末尾 8 MiB，超长行会跳过。");
        System.out.println((ready ? "找到开服完成记录。" : "未确认开服完成。")
                + (saved ? "找到世界保存结束记录。" : "未确认世界保存结束。"));
        if (longest > 0) System.out.printf(Locale.ROOT, "最长未响应告警 %.3f 秒，实际总停顿可能更长。%n", longest);
        for (var entry : issues.entrySet()) {
            var issue = entry.getKey();
            var count = entry.getValue();
            System.out.println("· " + issue.title + "，相关日志 " + count.lines + " 行"
                    + (count.last.isEmpty() ? "" : "，最近 " + count.last));
            System.out.println("  " + issue.action);
        }
        System.out.println("仅依据日志判断。没有检查存档内容、运行进程或数据库。");
        if (!issues.isEmpty()) return 3;
        if (partial || !ready || !saved) return 2;
        System.out.println("在已读范围内未发现已识别的异常。");
        return 0;
    }
}
