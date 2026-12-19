package cn.hotcoco.cocoheart.recorder;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 独立试验插件。全局任务只读统计，事件只加计数，不保存玩家身份或坐标。 */
public final class RecorderPlugin extends JavaPlugin implements Listener {
    private static final Set<String> PHASES = Set.of("idle", "city", "bases", "explore", "trade", "mixed", "recovery");
    private final AtomicLong joins = new AtomicLong();
    private final AtomicLong quits = new AtomicLong();
    private final AtomicLong kicks = new AtomicLong();
    private final AtomicLong teleports = new AtomicLong();
    private final AtomicLong opens = new AtomicLong();
    private final long pid = ProcessHandle.current().pid();
    private final long jvmStart = ManagementFactory.getRuntimeMXBean().getStartTime();
    private volatile String phase = "idle";
    private String run;
    private long origin;
    private long sequence;
    private SampleWriter writer;
    private ScheduledTask sampling;

    @Override public synchronized void onEnable() {
        run = System.getProperty("cocoheart.recording", "");
        Path parent = Path.of("observations");
        if (!run.matches("[0-9a-f]{32}") || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)
                || !Files.isDirectory(parent.resolve(run), LinkOption.NOFOLLOW_LINKS)
                || !"127.0.0.1".equals(Bukkit.getIp()) || !Bukkit.hasWhitelist()
                || !"cocoheart_trial_longrun".equals(Bukkit.getWorlds().getFirst().getName())) {
            getLogger().severe("仅限专用启动器创建的隔离白名单试验服。未启动记录。");
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }
        origin = System.nanoTime();
        writer = new SampleWriter(parent.resolve(run), message -> getLogger().severe(message));
        writer.start();
        Bukkit.getPluginManager().registerEvents(this, this);
        sampling = Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> sample(), 1L, 200L);
        getLogger().info("COCO_RECORD_START " + run);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void joined(PlayerJoinEvent event) { joins.incrementAndGet(); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) { quits.incrementAndGet(); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void kicked(PlayerKickEvent event) { kicks.incrementAndGet(); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void moved(PlayerTeleportEvent event) { teleports.incrementAndGet(); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void opened(InventoryOpenEvent event) { opens.incrementAndGet(); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender)) return true;
        if (args.length != 1 || !PHASES.contains(args[0])) return false;
        phase = args[0];
        sender.sendMessage("COCO_PHASE " + phase);
        return true;
    }

    private synchronized void sample() {
        if (writer == null || writer.failed()) return;
        long start = System.nanoTime();
        long stamp = System.currentTimeMillis();
        long elapsed = TimeUnit.NANOSECONDS.toMillis(start - origin);
        long index = ++sequence;
        var window = RegionWindow.capture();
        int online = Bukkit.getOnlinePlayers().size();
        writer.offer(run + "\t" + pid + "\t" + jvmStart + "\t" + index + "\t" + stamp + "\t" + elapsed
                + "\t" + phase + "\t" + online + "\t" + joins.get() + "\t" + quits.get() + "\t" + kicks.get()
                + "\t" + teleports.get() + "\t" + opens.get() + "\t" + window.regions + "\t" + window.missing
                + "\t" + window.slowId + "\t" + window.slowSamples + "\t" + window.p95 + "\t" + window.p99
                + "\t" + window.longest + "\t" + window.interval95 + "\t" + window.interval99 + "\t" + window.intervalMax
                + "\t" + window.intervalId + "\t" + (System.nanoTime() - start));
    }

    @Override public synchronized void onDisable() {
        if (sampling != null) sampling.cancel();
        if (writer == null) return;
        boolean flushed = writer.finish("{\"run\":\"" + run + "\",\"pid\":" + pid + ",\"jvmStartMs\":" + jvmStart
                + ",\"attempted\":" + sequence + ",\"elapsedMs\":" + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - origin)
                + ",\"wallMs\":" + System.currentTimeMillis());
        writer = null;
        if (flushed) getLogger().info("COCO_RECORD_CLOSED " + run);
        else getLogger().severe("COCO_RECORD_INCOMPLETE 记录未写完。");
    }
}
