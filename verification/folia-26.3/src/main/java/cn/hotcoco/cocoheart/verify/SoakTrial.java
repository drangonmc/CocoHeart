package cn.hotcoco.cocoheart.verify;

import java.lang.ref.WeakReference;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 单角色反复登录与离线。每次建立 4 个延时任务、4 个下一刻任务和一个周期任务。 */
public final class SoakTrial extends JavaPlugin implements Listener {
    private final List<WeakReference<Player>> previous = new ArrayList<>();
    private volatile int round;
    private Plugin delay;
    private Plugin ticker;
    private volatile boolean finished;

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) &&
                Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_soak"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            delay = Bukkit.getPluginManager().getPlugin("ClassicDelay");
            ticker = Bukkit.getPluginManager().getPlugin("PaperTicker");
            require(delay != null && ticker != null && delay.isEnabled() && ticker.isEnabled(), "samples");
            getLogger().info("SOAK_READY");
        }, 6);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var user = event.getPlayer();
        require(user.getName().equals("CocoTrial") && !finished, "actor");
        int n = ++round;
        user.setLevel(n);
        previous.add(new WeakReference<>(user));
        user.getScheduler().runDelayed(this, task -> {
            for (int i = 0; i < 4; i++) require(user.performCommand("remind"), "command");
            user.getScheduler().runDelayed(this, sample -> {
                require(pending(delay) == 4 && pending(ticker) == 1, "before departure " + n);
                getLogger().info("SOAK_LEAVE " + n + " pending=5");
            }, null, 9);
        }, null, 6);
    }

    @EventHandler
    public void quit(PlayerQuitEvent event) {
        int n = round;
        var id = event.getPlayer().getUniqueId();
        require(pending(delay) + pending(ticker) == 0, "pending at quit " + n);
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, check -> {
            if (Bukkit.getPlayer(id) != null) return;
            check.cancel();
            require(pending(delay) + pending(ticker) == 0, "pending after quit " + n);
            if (n == 1 || n % 25 == 0) sample(n);
            if (java.nio.file.Files.exists(java.nio.file.Path.of("finish.trial"))) {
                finished = true;
                for (var plugin : new Plugin[]{delay, ticker}) {
                    Bukkit.getPluginManager().disablePlugin(plugin);
                    require(!plugin.isEnabled() && pending(plugin) == 0
                            && HandlerList.getRegisteredListeners(plugin).isEmpty(), "disable");
                }
                sample(n);
                getLogger().info("SOAK_DONE " + n + " pending=0 listeners=0");
            } else {
                getLogger().info("SOAK_NEXT " + n + " pending=0");
            }
        }, 5, 1);
    }

    private void sample(int n) {
        // 仅隔离试验主动请求回收，弱引用仍存活的数量只作观察。
        System.gc();
        previous.removeIf(ref -> ref.get() == null);
        long heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
        getLogger().info("SOAK_SAMPLE round=" + n + " live=" + previous.size() + " heap=" + heap);
    }

    private int pending(Plugin plugin) {
        try {
            return (int) Class.forName("cn.hotcoco.cocoheart.compatibility.MessageTasks")
                    .getMethod("pending", Plugin.class).invoke(null, plugin);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void require(boolean ok, String what) {
        if (!ok) throw new IllegalStateException("soak " + what);
    }
}
