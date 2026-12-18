package cn.hotcoco.cocoheart.verify;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftLivingEntity;
import org.bukkit.entity.Cow;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 只在试验牛的战斗记录中登记，跳过实际扣血，不等待受伤间隔。 */
public final class CombatTrial extends JavaPlugin implements Listener {
    @Override
    public void onEnable() {
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !"combat".equals(System.getProperty("cocoheart.regionTrial"))
                || !Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_combat")) {
            throw new IllegalStateException("isolated test only");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void loaded(ServerLoadEvent event) {
        var world = Bukkit.getWorlds().getFirst();
        Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> {
            world.setChunkForceLoaded(0, 0, true);
            Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, job -> {
                Cow cow = world.spawn(new Location(world, 8.5, -58, 8.5), Cow.class);
                try {
                    inspect((CraftLivingEntity) cow);
                } finally {
                    cow.remove();
                }
            }, 10);
        }, 6);
    }

    private void inspect(CraftLivingEntity cow) {
        if (!Bukkit.isOwnedByCurrentRegion(cow)) throw new IllegalStateException("owner");
        var mob = cow.getHandle();
        var tracker = mob.getCombatTracker();
        var cause = mob.damageSources().generic();
        int early = 0, middle = 0;
        for (int i = 1; i <= 30_000; i++) {
            tracker.recordDamage(cause, i);
            if (i == 10_000) early = tracker.entries.size();
            if (i == 15_000) middle = tracker.entries.size();
        }
        int count = tracker.entries.size();
        boolean ordered = true;
        int expected = 30_001 - count;
        for (var entry : tracker.entries) {
            if (entry.damage() != expected++) ordered = false;
        }
        boolean pass = early == 10_000 && middle == 10_241 && count == middle && ordered;
        getLogger().info("WORLD_TRIAL_DONE combat " + (pass ? "PASS" : "FAIL")
                + " early=" + early + " middle=" + middle + " final=" + count + " ordered=" + ordered);
    }
}
