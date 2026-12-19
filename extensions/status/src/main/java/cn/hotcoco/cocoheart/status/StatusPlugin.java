package cn.hotcoco.cocoheart.status;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

public final class StatusPlugin extends JavaPlugin implements Listener {
    private static final String SELF = "cocoheart.status.self";
    private static final String BAR = "cocoheart.status.bar";
    private static final String REPORT = "cocoheart.status.report";
    private static final String RELOAD = "cocoheart.status.reload";
    private final ConcurrentHashMap<UUID, Display> active = new ConcurrentHashMap<>();
    private final Object lifecycle = new Object();
    private Object pending;
    private volatile Settings options;
    private volatile boolean running;
    private Path file;

    @Override public void onEnable() {
        saveDefaultConfig();
        file = getDataFolder().toPath().resolve("config.yml");
        try {
            options = Settings.read(file);
        } catch (IOException | IllegalArgumentException error) {
            getLogger().severe("状态工具配置未通过检查。请核对 config.yml，不会覆盖原文件。");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        synchronized (lifecycle) {
            running = true;
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override public void onDisable() {
        synchronized (lifecycle) {
            running = false;
            pending = null;
        }
        active.forEach((id, display) -> display.stop());
        active.clear();
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        hide(event.getPlayer());
    }

    private boolean chinese(CommandSender sender) {
        return !(sender instanceof Player p) || options.chinese(p.locale().getLanguage());
    }

    private static boolean here(Player player) {
        return Bukkit.isOwnedByCurrentRegion(player) && player.isConnected() && Bukkit.getPlayer(player.getUniqueId()) == player;
    }

    private static void say(CommandSender sender, boolean chinese, String zh, String en) {
        sender.sendMessage(chinese ? zh : en);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String alias, String[] args) {
        if (!running) return true;
        if (sender instanceof Player p && !Bukkit.isOwnedByCurrentRegion(p)) {
            String[] captured = args.clone();
            p.getScheduler().run(this, job -> {
                if (running && here(p)) execute(p, captured);
            }, null);
        } else if (sender instanceof Player || sender instanceof ConsoleCommandSender) {
            execute(sender, args);
        }
        return true;
    }

    private void execute(CommandSender sender, String[] args) {
        String action = args.length == 0 ? "here" : args[0].toLowerCase(Locale.ROOT);
        boolean zh = chinese(sender);
        if (args.length > 1 || !List.of("here", "show", "hide", "report", "reload").contains(action)) {
            say(sender, zh, "用法 /cocostatus " + String.join(" | ", actions(sender)),
                    "Usage /cocostatus " + String.join(" | ", actions(sender)));
            return;
        }
        if (action.equals("report") || action.equals("reload")) {
            String permission = action.equals("report") ? REPORT : RELOAD;
            if (!sender.hasPermission(permission)) {
                denied(sender, zh);
                return;
            }
            if (action.equals("report")) {
                Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                    if (!running) return;
                    var lines = FoliaRegions.report(options.limit(), zh);
                    reply(sender, REPORT, lines);
                });
            } else reload(sender, zh);
            return;
        }
        if (!(sender instanceof Player p)) {
            say(sender, zh, "控制台可用 cocostatus report 或 cocostatus reload。", "Use cocostatus report or reload.");
            return;
        }
        if (action.equals("hide")) {
            hide(p);
            say(p, zh, "个人延迟栏已关闭。", "Ping bar off.");
            return;
        }
        if (!p.hasPermission(SELF)) {
            denied(p, zh);
            return;
        }
        var rule = options.forWorld(p.getWorld().getKey().asString());
        if (action.equals("here")) {
            say(p, zh, "你的延迟 " + p.getPing() + " 毫秒。", "Your ping is " + p.getPing() + " ms.");
            if (rule.regionDetails()) {
                RegionNumbers numbers = FoliaRegions.local();
                if (numbers == null) say(p, zh, "本地区还没有有效样本。", "No local sample yet.");
                else p.sendMessage((zh ? "本地区最近 15 秒 · " : "Local region, last 15s · ") + numbers.line(zh));
            }
            return;
        }
        if (!p.hasPermission(BAR)) {
            denied(p, zh);
            return;
        }
        if (!rule.pingBar()) {
            hide(p);
            say(p, zh, "这个世界没有开启个人延迟栏。", "The ping bar is disabled in this world.");
            return;
        }
        show(p);
    }

    private void denied(CommandSender sender, boolean zh) {
        say(sender, zh, "你没有使用这项功能的权限。", "You do not have permission for this action.");
    }

    private void reply(CommandSender sender, String permission, List<String> lines) {
        if (sender instanceof Player player) {
            player.getScheduler().run(this, task -> {
                if (running && here(player) && player.hasPermission(permission)) lines.forEach(player::sendMessage);
            }, null);
        } else if (running) lines.forEach(sender::sendMessage);
    }

    private void reload(CommandSender sender, boolean zh) {
        Object request = new Object();
        synchronized (lifecycle) {
            if (!running) return;
            if (pending != null) {
                say(sender, zh, "正在读取配置，请稍后再试。", "A reload is already in progress.");
                return;
            }
            pending = request;
        }
        try {
            Bukkit.getAsyncScheduler().runNow(this, task -> {
                Settings next = null;
                String message;
                try {
                    next = Settings.read(file);
                    message = zh ? "状态工具配置已更新。" : "Status configuration reloaded.";
                } catch (IOException | IllegalArgumentException invalid) {
                    String key = invalid instanceof IOException ? "config.yml" : invalid.getMessage();
                    message = zh ? "配置未生效，继续使用上一版。请检查 " + key
                            : "Reload refused. Previous settings kept. Check " + key;
                }
                synchronized (lifecycle) {
                    // 上次停用前开始的读取不能覆盖重启后的设置。
                    if (pending != request) return;
                    pending = null;
                    if (!running || !isEnabled()) return;
                    if (next != null) options = next;
                    reply(sender, RELOAD, List.of(message));
                }
            });
        } catch (RuntimeException failed) {
            synchronized (lifecycle) {
                if (pending == request) pending = null;
            }
            throw failed;
        }
    }

    // 只为主动请求的角色创建任务。每次回到当前玩家所在地区，切世界、撤权或断线均会清理。
    private void show(Player player) {
        UUID id = player.getUniqueId();
        var display = new Display(player);
        var prior = active.putIfAbsent(id, display);
        if (prior != null) {
            if (prior.player == player) {
                say(player, chinese(player), "个人延迟栏已经开启。", "Ping bar already on.");
                return;
            }
            prior.stop();
            if (!active.replace(id, prior, display)) return;
        }
        boolean started = false;
        try {
            started = display.start();
        } finally {
            if (!running || !started) {
                active.remove(id, display);
                display.stop();
            }
        }
    }

    private void hide(Player player) {
        UUID id = player.getUniqueId();
        var display = active.get(id);
        if (display != null && display.player == player && active.remove(id, display)) display.stop();
    }

    private final class Display {
        private final Player player;
        private ScheduledTask task;
        private BossBar bar;
        private boolean stopped;

        Display(Player player) {
            this.player = player;
        }

        private synchronized boolean start() {
            if (stopped || !running || !here(player)) return false;
            task = player.getScheduler().runAtFixedRate(StatusPlugin.this, job -> refresh(), this::retire, 20, 20);
            if (task == null) return false;
            bar = Bukkit.createBossBar(title(), BarColor.BLUE, BarStyle.SOLID);
            bar.addPlayer(player);
            return true;
        }

        private String title() {
            return (chinese(player) ? "延迟 · " : "Ping · ") + player.getPing() + " ms";
        }

        private void retire() {
            active.remove(player.getUniqueId(), this);
            stop();
        }

        private synchronized void refresh() {
            if (stopped) return;
            if (!running || !here(player) || !player.hasPermission(SELF) || !player.hasPermission(BAR)
                    || !options.forWorld(player.getWorld().getKey().asString()).pingBar()) {
                retire();
                return;
            }
            String title = title();
            if (!title.equals(bar.getTitle())) bar.setTitle(title);
        }

        private synchronized void stop() {
            if (stopped) return;
            stopped = true;
            if (task != null) task.cancel();
            // 匿名栏只由当前 Display 持有。全局停用时仅发隐藏包，避免跨地区取得玩家实体。
            if (bar != null) {
                bar.setVisible(false);
                bar = null;
            }
        }
    }

    private static List<String> actions(CommandSender sender) {
        var commands = new ArrayList<String>();
        if (sender instanceof Player) {
            if (sender.hasPermission(SELF)) {
                commands.add("here");
                if (sender.hasPermission(BAR)) commands.add("show");
            }
            commands.add("hide");
        }
        if (sender.hasPermission(REPORT)) commands.add("report");
        if (sender.hasPermission(RELOAD)) commands.add("reload");
        return commands;
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) return List.of();
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return actions(sender).stream().filter(name -> name.startsWith(prefix)).toList();
    }
}
