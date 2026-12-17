package cn.hotcoco.cocoheart.compatibility;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.minecraft.world.entity.Entity;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** 只给核对过的消息调用使用。等待和跨区交接都由 Folia 原来的玩家调度器负责。 */
public final class MessageTasks {
    // 两个归属共用一把只保护登记表的锁。插件回调和玩家队列操作都在锁外。
    private static final Map<Plugin, Set<Job>> ACTIVE = new IdentityHashMap<>();
    private static final Map<CraftPlayer, Set<Job>> SESSIONS = new IdentityHashMap<>();

    private MessageTasks() {}

    public static void runTask(BukkitScheduler scheduler, Plugin plugin, Player actor, Runnable message) {
        submit(plugin, actor, message, null, 1, 0);
    }

    public static void runTaskLater(BukkitScheduler scheduler, Plugin plugin, Player actor, Runnable message, long delay) {
        submit(plugin, actor, message, null, Math.max(1, delay), 0);
    }

    public static void runTaskTimer(BukkitScheduler scheduler, Plugin plugin, Player actor, Runnable message,
                                    long delay, long period) {
        if (period < 1) throw new IllegalArgumentException("Expected positive message interval");
        submit(plugin, actor, message, null, Math.max(1, delay), period);
    }

    public static void repeat(BukkitScheduler scheduler, Plugin plugin, Player actor, Consumer<BukkitTask> reminder,
                              long delay, long period) {
        if (period < 1) throw new IllegalArgumentException("Expected positive message interval");
        submit(plugin, actor, null, reminder, Math.max(1, delay), period);
    }

    private static void submit(Plugin plugin, Player actor, Runnable message, Consumer<BukkitTask> reminder,
                               long delay, long period) {
        if (!(actor instanceof CraftPlayer user) || !Bukkit.isOwnedByCurrentRegion(user) || !user.isOnline()) {
            throw new IllegalStateException("Message must start on the current player's region");
        }
        if (user.getHandle().hasDisconnected() || user.getHandle().connection == null || user.getHandle().connection.isDisconnected()) return;
        Job job = new Job(new Delivery(plugin, user, message, reminder), period);
        synchronized (ACTIVE) {
            if (!plugin.isEnabled()) return;
            if (ACTIVE.getOrDefault(plugin, Set.of()).size() >= 4096
                    || SESSIONS.getOrDefault(user, Set.of()).size() >= 128) {
                throw new IllegalStateException("CocoHeart: too many pending player reminders");
            }
            ACTIVE.computeIfAbsent(plugin, ignored -> new HashSet<>()).add(job);
            SESSIONS.computeIfAbsent(user, ignored -> new HashSet<>()).add(job);
        }
        job.queue(delay);
    }

    public static int pending(Plugin plugin) {
        synchronized (ACTIVE) {
            return ACTIVE.getOrDefault(plugin, Set.of()).size();
        }
    }

    public static void release(Plugin plugin) {
        cancel(ACTIVE, plugin);
    }

    // 不等最后一次玩家档保存完成。按本次连接的对象清理，不能按名字取消重登后的任务。
    public static void depart(CraftPlayer user) {
        cancel(SESSIONS, user);
    }

    private static <T> void cancel(Map<T, Set<Job>> index, T owner) {
        Set<Job> removed;
        synchronized (ACTIVE) {
            removed = index.remove(owner);
        }
        if (removed != null) {
            for (Job job : removed) job.cancel();
        }
    }

    private static <T> void unlink(Map<T, Set<Job>> index, T owner, Job job) {
        var jobs = index.get(owner);
        if (jobs != null && jobs.remove(job) && jobs.isEmpty()) index.remove(owner);
    }

    private record Delivery(Plugin plugin, CraftPlayer player, Runnable action, Consumer<BukkitTask> reminder) {}

    /** 只交给正在执行的那次回调。检查器只接受 cancel 和 isCancelled，不伪造全服任务编号。 */
    private record OwnTask(Job job, Plugin owner) implements BukkitTask {
        @Override public void cancel() { job.finish(); }
        @Override public boolean isCancelled() { return job.delivery == null; }
        @Override public Plugin getOwner() { return owner; }
        @Override public boolean isSync() { return true; }
        @Override public int getTaskId() { throw new UnsupportedOperationException("No global Bukkit task id"); }
    }

    private static final class Job implements Consumer<Entity> {
        private volatile Delivery delivery;
        private final long period;

        Job(Delivery delivery, long period) {
            this.delivery = delivery;
            this.period = period;
        }

        private synchronized void queue(long delay) {
            Delivery current = delivery;
            if (current == null) return;
            boolean queued = false;
            try {
                queued = current.plugin().isEnabled()
                        && current.player().taskScheduler.schedule(this, retired -> finish(), delay);
            } finally {
                if (!queued) finish();
            }
        }

        private synchronized void finish() {
            Delivery current = delivery;
            if (current == null) return;
            delivery = null;
            synchronized (ACTIVE) {
                unlink(ACTIVE, current.plugin(), this);
                unlink(SESSIONS, current.player(), this);
            }
        }

        private synchronized void cancel() {
            Delivery current = delivery;
            if (current != null) {
                finish();
                current.player().taskScheduler.cocoheart$removeMessage(this);
            }
        }

        @Override
        public void accept(Entity entity) {
            Delivery current = delivery;
            if (current == null) return;
            boolean repeat = false;
            try {
                CraftPlayer user = current.player();
                if (!current.plugin().isEnabled() || !Bukkit.isOwnedByCurrentRegion(user)
                        || !user.isOnline() || user.getHandle().connection == null
                        || user.getHandle().hasDisconnected() || user.getHandle().connection.isDisconnected() || user.getHandle() != entity || Bukkit.getPlayer(user.getUniqueId()) != user) {
                    return;
                }
                if (current.reminder() == null) current.action().run();
                else current.reminder().accept(new OwnTask(this, current.plugin()));
                repeat = period > 0 && delivery != null;
            } catch (RuntimeException | LinkageError failure) {
                current.plugin().getLogger().log(Level.WARNING, "CocoHeart stopped a player message task", failure);
            } finally {
                if (repeat) queue(period);
                else finish();
            }
        }
    }
}
