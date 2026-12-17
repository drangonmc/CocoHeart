package cn.hotcoco.cocoheart.maintenance;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 服主主动执行的维护入口。不拦截正常关服或其他工具直接停用插件。 */
public final class VaultMaintenance extends JavaPlugin implements Listener {
    private volatile Run active;
    // 只保留尚未确认的关窗记录，不能在一次取消后忘记已经关闭的窗口。
    private final Map<AxoProfile.Key, AxoProfile.Page> unconfirmed = new ConcurrentHashMap<>();
    private final AtomicInteger revision = new AtomicInteger();
    private volatile boolean uncertain;
    private volatile AxoProfile watcher;

    @Override
    public void onEnable() {
        var target = Bukkit.getPluginManager().getPlugin("AxoVaults");
        if (target != null && "2.0.4".equals(target.getPluginMeta().getVersion())) {
            try { watcher = new AxoProfile(target); }
            catch (Exception error) { getLogger().warning("无法监视仓库关闭，维护停用已禁用。"); }
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        active = null;
        unconfirmed.clear();
        watcher = null;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender != Bukkit.getConsoleSender()) {
            sender.sendMessage("只能在服务器本机控制台执行。");
            return true;
        }
        if (args.length != 1) return false;
        if (args[0].equalsIgnoreCase("cancel")) {
            Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                Run run = active;
                if (run != null) run.abort("服主取消");
                else getLogger().info("没有待处理的维护。");
            });
            return true;
        }
        if (!args[0].equalsIgnoreCase("AxoVaults")) return false;
        Bukkit.getGlobalRegionScheduler().execute(this, this::start);
        return true;
    }

    private void start() {
        if (active != null) {
            getLogger().warning("正在核对仓库。可用 cocoheartmaintain cancel 取消。");
            return;
        }
        Plugin target = Bukkit.getPluginManager().getPlugin("AxoVaults");
        if (uncertain) {
            getLogger().warning("之前有无法确认的仓库关窗，不会自动停用。请先检查仓库与保存记录。");
            return;
        }
        if (watcher == null || target == null || !target.isEnabled() || !"2.0.4".equals(target.getPluginMeta().getVersion())) {
            getLogger().warning("没有正在运行的 AxoVaults 2.0.4，未执行停用。");
            return;
        }
        try {
            Run run = new Run(target);
            active = run;
            run.timeout = Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> run.abort("核对超时"), 240);
            getLogger().info("开始核对仓库，暂时拒绝重新打开。");
            run.checkFiles(false);
        } catch (Exception e) {
            active = null;
            getLogger().warning("未执行停用，无法识别插件来源 " + e.getMessage());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void opening(InventoryOpenEvent event) {
        Run run = active;
        if (run != null && run.profile.owns(event.getInventory())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("仓库正在维护，请稍后再试。");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void closed(org.bukkit.event.inventory.InventoryCloseEvent event) {
        var profile = watcher;
        if (profile == null || !(event.getPlayer() instanceof Player p) || !profile.owns(event.getInventory())) return;
        try {
            var top = event.getInventory();
            if (!profile.isVault(top)) return;
            remember(profile, profile.snapshot(p, top));
        } catch (Exception failure) {
            uncertain = true;
            getLogger().warning("发现无法确认的仓库关窗，暂停自动停用。" + failure.getMessage());
        }
    }

    private void remember(AxoProfile profile, AxoProfile.Page page) {
        if (unconfirmed.size() >= 256 && !unconfirmed.containsKey(page.key())) {
            uncertain = true;
            return;
        }
        unconfirmed.put(page.key(), page);
        revision.incrementAndGet();
        if (active != null) return;
        // 手动关窗也需留下凭据，核对完成后才释放。没有周期性全服扫描。
        Bukkit.getAsyncScheduler().runDelayed(this, job -> {
            if (active != null || unconfirmed.get(page.key()) != page) return;
            try {
                if (profile.matches(page) && active == null) unconfirmed.remove(page.key(), page);
            } catch (Exception waiting) {
                getLogger().fine("待维护时重新核对关窗记录");
            }
        }, 3, java.util.concurrent.TimeUnit.SECONDS);
    }

    @EventHandler
    public void stopped(org.bukkit.event.server.PluginDisableEvent event) {
        if (!"AxoVaults".equals(event.getPlugin().getName())) return;
        Run run = active;
        if (run != null && !run.committing) run.fail("仓库插件已由其他入口停用");
        watcher = null;
        unconfirmed.clear();
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void command(org.bukkit.event.player.PlayerCommandPreprocessEvent event) {
        if (active == null) return;
        if (!event.getMessage().startsWith("/")) return;
        var name = event.getMessage().split(" ", 2)[0].substring(1).toLowerCase(java.util.Locale.ROOT);
        if (name.startsWith("axovaults:")) name = name.substring("axovaults:".length());
        if (java.util.Set.of("axovault", "axovaults", "vault", "vaults", "pv", "av", "backpack", "playervault").contains(name)) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("仓库正在维护，请稍后再试。");
        }
    }

    private enum Step { COLLECT, CLOSE, VERIFY }

    private final class Run {
        private final Plugin target;
        private final AxoProfile profile;
        private final Map<UUID, AxoProfile.Page> pages = new ConcurrentHashMap<>();
        private ScheduledTask timeout;
        private final AtomicInteger closed = new AtomicInteger();
        private int matched;
        private int checkedRevision;
        private int checkedCount;
        private volatile boolean committing;
        private volatile boolean cancelled;
        private final AtomicInteger inClose = new AtomicInteger();

        Run(Plugin target) throws Exception {
            this.target = target;
            this.profile = new AxoProfile(target);
        }

        private boolean current() {
            return !cancelled && active == this && target.isEnabled() && Bukkit.getPluginManager().getPlugin("AxoVaults") == target;
        }

        private void abort(String reason) {
            if (active != this) return;
            cancelled = true;
            if (inClose.get() != 0) {
                Bukkit.getGlobalRegionScheduler().run(VaultMaintenance.this, task -> abort(reason));
                return;
            }
            active = null;
            timeout.cancel();
            getLogger().warning("维护中止，未执行停用。请检查仓库和存盘记录。" + reason);
        }

        private void fail(String reason) {
            if (active != this) return;
            cancelled = true;
            Bukkit.getGlobalRegionScheduler().execute(VaultMaintenance.this, () -> abort(reason));
        }

        private void checkFiles(boolean closing) {
            Bukkit.getAsyncScheduler().runNow(VaultMaintenance.this, task -> {
                if (active != this) return;
                try {
                    if (!closing) {
                        profile.checkSource();
                        Bukkit.getGlobalRegionScheduler().execute(VaultMaintenance.this, () -> visit(Step.COLLECT));
                        return;
                    }
                    profile.checkConfig();
                    int at = revision.get();
                    var pending = List.copyOf(unconfirmed.values());
                    boolean same = !pending.isEmpty();
                    for (var page : pending) {
                        if (!profile.matches(page)) {
                            same = false;
                            break;
                        }
                    }
                    boolean verified = same;
                    Bukkit.getGlobalRegionScheduler().execute(VaultMaintenance.this, () -> filesChecked(verified && revision.get() == at, at, pending.size()));
                } catch (Exception ex) {
                    if (closing) {
                        // 关窗后短时文件不存在、正在替换或尚未写完，继续等待到本次超时。
                        Bukkit.getGlobalRegionScheduler().execute(VaultMaintenance.this,
                                () -> filesChecked(false, revision.get(), 0));
                    } else fail("文件检查失败 " + ex.getMessage());
                }
            });
        }

        private void filesChecked(boolean same, int at, int count) {
            if (!current()) return;
            if (uncertain) { abort("有未能识别的仓库"); return; }
            matched = same ? (checkedRevision == at ? matched + 1 : 1) : 0;
            checkedRevision = at;
            checkedCount = count;
            if (matched >= 2) {
                visit(Step.VERIFY);
            } else {
                Bukkit.getGlobalRegionScheduler().runDelayed(VaultMaintenance.this, task -> {
                    if (current()) checkFiles(true);
                }, 10);
            }
        }

        private void visit(Step step) {
            if (!current()) return;
            if (!profile.usesLocalVaults(target)) {
                abort("正在使用的仓库存储与本地 YAML 目录不符");
                return;
            }
            List<Player> players = List.copyOf(Bukkit.getOnlinePlayers());
            AtomicInteger left = new AtomicInteger(players.size());
            if (players.isEmpty()) {
                next(step);
                return;
            }
            for (Player p : players) {
                var id = p.getUniqueId();
                Runnable gone = () -> {
                    if (pages.containsKey(id)) fail("仓库玩家已退出");
                    else if (left.decrementAndGet() == 0) Bukkit.getGlobalRegionScheduler().execute(VaultMaintenance.this, () -> next(step));
                };
                var handle = p.getScheduler().run(VaultMaintenance.this, task -> {
                    if (active != this) return;
                    try {
                        inspect(p, step);
                        if (left.decrementAndGet() == 0) {
                            Bukkit.getGlobalRegionScheduler().execute(VaultMaintenance.this, () -> next(step));
                        }
                    } catch (Exception ex) {
                        fail("界面核对失败 " + ex.getMessage());
                    }
                }, gone);
                if (handle == null) gone.run();
            }
        }

        private void inspect(Player p, Step step) throws Exception {
            if (!current()) return;
            if (!Bukkit.isOwnedByCurrentRegion(p)) throw new IllegalStateException("玩家所在地区发生变化");
            if (!p.isConnected()) {
                if (pages.containsKey(p.getUniqueId())) throw new IllegalStateException("仓库玩家已离开");
                return;
            }
            var top = p.getOpenInventory().getTopInventory();
            var previous = pages.get(p.getUniqueId());
            if (!profile.owns(top)) {
                if (step == Step.CLOSE && previous != null) throw new IllegalStateException("窗口已变化");
                return;
            }
            if (step == Step.VERIFY) throw new IllegalStateException("仍有仓库打开");
            if (!p.getItemOnCursor().getType().isAir()) throw new IllegalStateException("请先放下鼠标上的物品");
            var page = profile.snapshot(p, top);
            if (step == Step.COLLECT) {
                pages.put(p.getUniqueId(), page);
            } else {
                if (!page.equals(previous)) throw new IllegalStateException("仓库内容已变化");
                inClose.incrementAndGet();
                try {
                    if (!current()) return;
                    remember(profile, page);
                    p.closeInventory();
                    if (profile.owns(p.getOpenInventory().getTopInventory())) throw new IllegalStateException("关窗失败");
                    closed.incrementAndGet();
                } finally {
                    inClose.decrementAndGet();
                }
            }
        }

        private void next(Step step) {
            if (!current()) return;
            switch (step) {
                case COLLECT -> {
                    if (pages.isEmpty() && unconfirmed.isEmpty()) abort("没有可核对的打开仓库，不自动停用。");
                    else visit(Step.CLOSE);
                }
                case CLOSE -> {
                    if (closed.get() != pages.size()) {
                        abort("有玩家在关窗前退出。");
                        return;
                    }
                    getLogger().info("已关闭并等待核对 " + pages.size() + " 个仓库。");
                    Bukkit.getGlobalRegionScheduler().runDelayed(VaultMaintenance.this, task -> {
                        if (current()) checkFiles(true);
                    }, 20);
                }
                case VERIFY -> {
                    if (!profile.usesLocalVaults(target) || uncertain || checkedRevision != revision.get() || checkedCount != unconfirmed.size()) {
                        abort("确认期间仓库发生变化");
                        return;
                    }
                    committing = true;
                    timeout.cancel();
                    try {
                        Bukkit.getPluginManager().disablePlugin(target);
                        if (target.isEnabled()) throw new IllegalStateException("插件仍处于启用状态");
                        getLogger().info("已核对 " + checkedCount + " 个仓库并停用 AxoVaults。");
                    } catch (RuntimeException failure) {
                        getLogger().severe("停用未确认，请核实插件状态。" + failure.getMessage());
                    } finally {
                        active = null;
                    }
                }
            }
        }
    }
}
