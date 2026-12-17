package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 用两个地区模拟扣出七个物品时停用。两步分开的反例只用于本机一次性试验。 */
public final class SettlementTrial extends JavaPlugin implements Listener {
    private final boolean split = Files.exists(Path.of("split.trial"));
    private final boolean defer = Files.exists(Path.of("defer.trial"));
    private final boolean read = Files.exists(Path.of("read.trial"));
    private final AtomicInteger arrived = new AtomicInteger();
    private final AtomicInteger entered = new AtomicInteger();
    private final AtomicInteger checked = new AtomicInteger();
    private final CountDownLatch disabled = new CountDownLatch(1);
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final Set<Player> actors = ConcurrentHashMap.newKeySet();
    private volatile Plugin owner;

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && Bukkit.getWorlds().getFirst().getName()
                .equals("cocoheart_trial_settlement"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            owner = Bukkit.getPluginManager().getPlugin("ActivationOwner");
            require(owner != null && owner.isEnabled(), "sample");
            getLogger().info("SETTLE_READY");
        }, 6);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        require(Set.of("CocoWest", "CocoEast").contains(p.getName()), "actor");
        p.setInvulnerable(true);
        later(p, 6, () -> {
            if (read) {
                check(p);
                return;
            }
            int x = west(p) ? -1536 : 1536;
            p.teleportAsync(new Location(p.getWorld(), x + .5, -60, 8.5)).thenAccept(ok -> {
                require(ok, "arrival");
                later(p, 4, () -> {
                    require(regions.add(TickRegionScheduler.getCurrentRegion().id), "regions merged");
                    p.getInventory().setItem(7, new ItemStack(kind(p), 17));
                    p.saveData();
                    actors.add(p);
                    if (arrived.incrementAndGet() == 2) {
                        for (Player actor : actors) later(actor, 3, () -> start(actor));
                    }
                });
            });
        });
    }

    private void start(Player p) {
        var handle = west(p)
                ? Bukkit.getRegionScheduler().runAtFixedRate(owner, p.getLocation(), task -> transfer(p), 3, 8)
                : p.getScheduler().runAtFixedRate(owner, task -> transfer(p), null, 3, 8);
        require(handle != null, "missing handle");
        later(p, 43, () -> {
            require(handle.getExecutionState() == ScheduledTask.ExecutionState.CANCELLED, "repeat still active");
            check(p);
            p.saveData();
        });
    }

    private void transfer(Player p) {
        require(Bukkit.isOwnedByCurrentRegion(p) && owner.isEnabled(), "ownership");
        require(new ItemStack(kind(p), 17).equals(p.getInventory().getItem(7)) && p.getEnderChest().isEmpty(), "seed");
        var credit = new ItemStack(kind(p), 7);
        if (defer) {
            // 需要稍后才能处理时，先保留来源。等到执行时再一并检查、扣除和放入。
            p.getScheduler().runDelayed(owner, pay -> {
                require(new ItemStack(kind(p), 17).equals(p.getInventory().getItem(7))
                        && p.getEnderChest().isEmpty(), "changed before commit");
                p.getInventory().setItem(7, new ItemStack(kind(p), 10));
                p.getEnderChest().setItem(9, credit);
            }, null, 15);
        } else {
            if (split) p.getScheduler().runDelayed(owner, pay -> p.getEnderChest().setItem(9, credit), null, 15);
            p.getInventory().setItem(7, new ItemStack(kind(p), 10));
        }
        if (entered.incrementAndGet() == 2) {
            Bukkit.getGlobalRegionScheduler().execute(this, () -> {
                Bukkit.getPluginManager().disablePlugin(owner);
                require(!owner.isEnabled(), "disable");
                getLogger().info("SETTLE_STOP active=2");
                disabled.countDown();
            });
        }
        // 强制让停用发生在两步之间，仅测试线程使用，超时判失败。
        try {
            require(disabled.await(2, TimeUnit.SECONDS), "stop timeout");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
        if (!split && !defer) p.getEnderChest().setItem(9, credit);
    }

    private void check(Player p) {
        var bag = p.getInventory();
        var chest = p.getEnderChest();
        var dest = chest.getItem(9);
        int amount = dest == null || dest.getType().isAir() ? 0 : dest.getAmount();
        var other = west(p) ? Material.DIAMOND : Material.EMERALD;
        int left = defer ? 17 : 10;
        require(new ItemStack(kind(p), left).equals(bag.getItem(7)) && bag.all(kind(p)).size() == 1
                && (amount == 0 || new ItemStack(kind(p), 7).equals(dest))
                && chest.all(kind(p)).size() == (amount == 0 ? 0 : 1)
                && bag.all(other).isEmpty() && chest.all(other).isEmpty(), "wrong inventory");
        getLogger().info("SETTLE_ITEM " + p.getName() + " bag=" + left + " ender=" + amount);
        if (checked.incrementAndGet() == 2) getLogger().info("SETTLE_DONE calls=" + entered.get());
    }

    private void later(Player p, long ticks, Runnable job) {
        p.getScheduler().runDelayed(this, task -> {
            require(Bukkit.isOwnedByCurrentRegion(p), "wrong owner");
            job.run();
        }, null, ticks);
    }

    private static boolean west(Player p) { return "CocoWest".equals(p.getName()); }
    private static Material kind(Player p) { return west(p) ? Material.EMERALD : Material.DIAMOND; }
    private static void require(boolean ok, String detail) {
        if (!ok) throw new IllegalStateException("settlement " + detail);
    }
}
