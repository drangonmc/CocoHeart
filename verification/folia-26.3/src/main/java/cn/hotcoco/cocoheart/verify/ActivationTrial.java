package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 用独立的任务所有者确认停用边界。只在这个无其他业务插件的临时世界制造受控顺序。 */
public final class ActivationTrial extends JavaPlugin implements Listener {
    private final boolean resume = Files.exists(Path.of("resume.trial"));
    private final boolean read = Files.exists(Path.of("read.trial"));

    @Override
    public void onEnable() {
        require(Bukkit.getIp().equals("127.0.0.1") && Bukkit.getWorlds().getFirst().getName()
                .equals("cocoheart_trial_activation"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        require(p.getName().equals("CocoTrial"), "actor");
        p.setInvulnerable(true);
        p.getScheduler().runDelayed(this, tick -> {
            if (read) getLogger().info("ACTIVATION_READ stale=" + check(p));
            else queue(p);
        }, null, 6);
    }

    private void queue(Player p) {
        var api = Bukkit.getPluginManager();
        Plugin owner = api.getPlugin("ActivationOwner");
        require(owner != null && owner.isEnabled(), "owner");
        require(p.getInventory().isEmpty(), "inventory");
        var region = Bukkit.getRegionScheduler();
        var location = p.getLocation();
        var player = p.getScheduler();
        region.execute(owner, location, () -> old(p, 0));
        ScheduledTask place = region.runDelayed(owner, location, job -> old(p, 1), 25);
        ScheduledTask places = region.runAtFixedRate(owner, location, job -> old(p, 2), 25, 10);
        require(player.execute(owner, () -> old(p, 3), null, 25), "entity execute");
        ScheduledTask once = player.runDelayed(owner, job -> old(p, 4), null, 25);
        ScheduledTask many = player.runAtFixedRate(owner, job -> old(p, 5), null, 25, 10);
        require(once != null && many != null, "unavailable");

        // 保证同一个地区还没有取出第一条即时任务。仅试验用，超时判失败。
        var stopped = new CountDownLatch(1);
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            api.disablePlugin(owner);
            require(!owner.isEnabled(), "disable");
            if (resume) api.enablePlugin(owner);
            require(owner.isEnabled() == resume, "resume");
            getLogger().info("ACTIVATION_STOP resumed=" + resume);
            stopped.countDown();
        });
        try {
            require(stopped.await(2, TimeUnit.SECONDS), "disable timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        player.runDelayed(this, job -> p.getInventory().setItem(7, new ItemStack(Material.EMERALD, 13)), null, 10);
        if (resume) {
            player.runDelayed(owner, job -> p.getInventory().setItem(8, new ItemStack(Material.DIAMOND, 7)), null, 10);
            region.runDelayed(owner, location, job -> p.getInventory().setItem(6, new ItemStack(Material.IRON_INGOT, 9)), 10);
        }
        player.runDelayed(this, ignored -> {
            String states = place.getExecutionState() + "," + places.getExecutionState() + ","
                    + once.getExecutionState() + "," + many.getExecutionState();
            places.cancel();
            many.cancel();
            p.saveData();
            getLogger().info("ACTIVATION_END stale=" + check(p) + " states=" + states);
        }, null, 55);
    }

    private void old(Player p, int slot) {
        require(Bukkit.isOwnedByCurrentRegion(p), "player region");
        p.getInventory().setItem(slot, new ItemStack(Material.STICK, slot + 1));
        getLogger().info("ACTIVATION_OLD slot=" + slot);
    }

    private String check(Player p) {
        var bag = p.getInventory();
        require(new ItemStack(Material.EMERALD, 13).equals(bag.getItem(7)), "independent task");
        if (resume) {
            require(new ItemStack(Material.DIAMOND, 7).equals(bag.getItem(8))
                    && new ItemStack(Material.IRON_INGOT, 9).equals(bag.getItem(6)), "new tasks");
        }
        StringBuilder slots = new StringBuilder();
        for (int i = 0; i < 6; ++i) {
            var found = bag.getItem(i);
            if (found != null && !found.getType().isAir()) {
                require(new ItemStack(Material.STICK, i + 1).equals(found), "wrong item");
                slots.append(i);
            }
        }
        return slots.isEmpty() ? "none" : slots.toString();
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("activation " + message);
    }
}
