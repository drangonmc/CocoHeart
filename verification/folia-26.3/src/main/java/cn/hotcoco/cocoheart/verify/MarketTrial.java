package cn.hotcoco.cocoheart.verify;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftVillager;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 在多人共用的走道观察 216 名农民。只保留编号、坐标和弱引用，避免测试自身把村民留在内存中。 */
public final class MarketTrial extends JavaPlugin implements Listener {
    private static final int SIZE = 216;
    private final Map<UUID, BlockPos> jobs = new HashMap<>();
    private final List<WeakReference<Object>> old = new ArrayList<>();
    private final Set<UUID> walked = new HashSet<>();
    private final Set<UUID> restocked = new HashSet<>();
    private World world;
    private Player player;
    private int round;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_market"));
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> world.setTime(3000), 3);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        require(player == null && event.getPlayer().getName().equals("CocoTrial"));
        player = event.getPlayer();
        later(10, () -> {
            player.setInvulnerable(true);
            player.setAllowFlight(true);
            player.setFlying(true);
            travel(400, this::build);
        });
    }

    private void later(long ticks, Runnable work) {
        player.getScheduler().runDelayed(this, task -> work.run(), null, ticks);
    }

    private void travel(int x, Runnable ready) {
        player.teleportAsync(new Location(world, x + .5, -53, 1544.5)).thenAccept(ok -> {
            require(ok);
            later(40, ready);
        });
    }

    private void build() {
        var level = ((CraftWorld) world).getHandle();
        for (int row = 0; row < 12; ++row) {
            int z = 1520 + row * 4;
            for (int x = 381; x <= 418; x++) {
                for (int dz = 0; dz <= 4; ++dz) {
                    if (x != 381 && x != 418 && dz != 0 && dz != 4) continue;
                    for (int y = -60; y < -56; ++y) world.getBlockAt(x, y, z + dz).setType(Material.GLASS, false);
                }
            }
            for (int i = 0; i < 18; ++i) world.getBlockAt(382 + 2 * i, -60, z + 1).setType(Material.COMPOSTER);
        }
        later(20, () -> {
            for (int i = 0; i < SIZE; ++i) {
                var job = new BlockPos(382 + (i % 18) * 2, -60, 1521 + (i / 18) * 4);
                var spot = new Location(world, job.getX() + 1.5, -60, job.getZ() + 2.5);
                var worker = world.spawn(spot, Villager.class, v -> {
                    v.setAdult();
                    v.setProfession(Villager.Profession.FARMER);
                    v.setRemoveWhenFarAway(false);
                    v.setInvulnerable(true);
                });
                worker.setProfession(Villager.Profession.FARMER);
                worker.setVillagerExperience(1);
                var villager = ((CraftVillager) worker).getHandle();
                villager.refreshBrain(level);
                require(level.getPoiManager().take(type -> true, (type, pos) -> job.equals(pos), job, 1).isPresent());
                villager.getBrain().setMemory(MemoryModuleType.JOB_SITE, GlobalPos.of(level.dimension(), job));
                villager.getOffers().getFirst().setToOutOfStock();
                jobs.put(worker.getUniqueId(), job);
            }
            later(40, () -> observe(40));
        });
    }

    private void observe(int tick) {
        int found = 0, assigned = 0;
        for (var id : jobs.keySet()) {
            var entity = Bukkit.getEntity(id);
            if (entity == null || !Bukkit.isOwnedByCurrentRegion(entity)) continue;
            var job = jobs.get(entity.getUniqueId());
            if (job == null) continue;
            var villager = ((CraftVillager) entity).getHandle();
            require(villager.isAlive() && !villager.isNoAi());
            if (found == 0 && tick == 40) getLogger().info("worker status " + ((Villager) entity).getProfession()
                    + " " + villager.getBrain().getMemory(MemoryModuleType.JOB_SITE));
            found++;
            if (villager.getBrain().getMemory(MemoryModuleType.JOB_SITE).filter(p -> p.pos().equals(job)).isPresent()) assigned++;
            if (villager.blockPosition().getZ() != job.getZ() + 2) walked.add(entity.getUniqueId());
            if (!villager.getOffers().isEmpty() && !villager.getOffers().getFirst().isOutOfStock()) restocked.add(entity.getUniqueId());
            if (tick == 600) old.add(new WeakReference<>(villager));
        }
        if (found != SIZE) throw new IllegalStateException("missing workers tick=" + tick + " found=" + found);
        if (tick < 600) {
            later(40, () -> observe(tick + 40));
            return;
        }
        getLogger().info("MARKET_SAMPLE round=" + round + " found=" + found + " jobs=" + assigned
                + " walked=" + walked.size() + " restocked=" + restocked.size());
        require(assigned == SIZE && !walked.isEmpty() && !restocked.isEmpty());
        if (round == 2) getLogger().info("FIELD_DONE market");
        else travel(2400, () -> released(0));
    }

    private void released(int tries) {
        int loaded = 0;
        for (int x = 23; x <= 26; ++x) for (int z = 95; z <= 98; ++z) if (world.isChunkLoaded(x, z)) loaded++;
        if (loaded != 0 && tries < 20) {
            later(20, () -> released(tries + 1));
            return;
        }
        require(loaded == 0);
        var memory = java.lang.management.ManagementFactory.getMemoryMXBean();
        memory.gc();
        long live = old.stream().filter(ref -> ref.get() != null).count();
        getLogger().info("MARKET_RELEASE round=" + round + " chunks=" + loaded + " weakLive=" + live
                + " heap=" + memory.getHeapMemoryUsage().getUsed());
        old.clear();
        ++round;
        travel(400, () -> observe(40));
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("market fixture incomplete");
    }
}
