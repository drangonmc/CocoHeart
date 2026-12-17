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

    @Override
    public void onEnable() {
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        active = null;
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
        if (target == null || !target.isEnabled() || !"2.0.4".equals(target.getPluginMeta().getVersion())) {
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

    private enum Step { COLLECT, CLOSE, VERIFY }

    private final class Run {
        private final Plugin target;
        private final AxoProfile profile;
        private final Map<UUID, AxoProfile.Page> pages = new ConcurrentHashMap<>();
        private ScheduledTask timeout;
        private final AtomicInteger closed = new AtomicInteger();
        private int matched;

        Run(Plugin target) throws Exception {
            this.target = target;
            this.profile = new AxoProfile(target);
        }

        private boolean current() {
            return active == this && target.isEnabled() && Bukkit.getPluginManager().getPlugin("AxoVaults") == target;
        }

        private void abort(String reason) {
            if (active != this) return;
            active = null;
            timeout.cancel();
            getLogger().warning("维护中止，未执行停用。请检查仓库和存盘记录。" + reason);
        }

        private void fail(String reason) {
            if (active == this) Bukkit.getGlobalRegionScheduler().execute(VaultMaintenance.this, () -> abort(reason));
        }

        private void checkFiles(boolean closing) {
            Bukkit.getAsyncScheduler().runNow(VaultMaintenance.this, task -> {
                if (active != this) return;
                try {
                    profile.checkSource();
                    if (!closing) {
                        Bukkit.getGlobalRegionScheduler().execute(VaultMaintenance.this, () -> visit(Step.COLLECT));
                        return;
                    }
                    boolean same = true;
                    for (var page : pages.values()) {
                        if (!profile.matches(page)) {
                            same = false;
                            break;
                        }
                    }
                    boolean verified = same;
                    Bukkit.getGlobalRegionScheduler().execute(VaultMaintenance.this, () -> filesChecked(verified));
                } catch (Exception ex) {
                    fail("文件检查失败 " + ex.getMessage());
                }
            });
        }

        private void filesChecked(boolean same) {
            if (!current()) return;
            matched = same ? matched + 1 : 0;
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
            List<Player> players = List.copyOf(Bukkit.getOnlinePlayers());
            AtomicInteger left = new AtomicInteger(players.size());
            if (players.isEmpty()) {
                next(step);
                return;
            }
            for (Player p : players) {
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
                }, () -> fail("玩家已退出"));
                if (handle == null) {
                    abort("玩家已离线");
                    return;
                }
            }
        }

        private void inspect(Player p, Step step) throws Exception {
            if (!current() || !p.isConnected() || !Bukkit.isOwnedByCurrentRegion(p)) throw new IllegalStateException("玩家已离开");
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
                if (active != this) return;
                p.closeInventory();
                if (profile.owns(p.getOpenInventory().getTopInventory())) throw new IllegalStateException("关窗失败");
                closed.incrementAndGet();
            }
        }

        private void next(Step step) {
            if (!current()) return;
            switch (step) {
                case COLLECT -> {
                    if (pages.isEmpty()) abort("没有可核对的打开仓库，不自动停用。");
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
                    timeout.cancel();
                    try {
                        Bukkit.getPluginManager().disablePlugin(target);
                        if (target.isEnabled()) throw new IllegalStateException("插件仍处于启用状态");
                        getLogger().info("已核对 " + pages.size() + " 个仓库并停用 AxoVaults。");
                    } finally {
                        active = null;
                    }
                }
            }
        }
    }
}
