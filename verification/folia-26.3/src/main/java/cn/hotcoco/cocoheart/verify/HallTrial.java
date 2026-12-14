package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftVillager;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 先建好同一座大厅，村民自行认领堆肥桶。逐档记录所在地区的计算时间。 */
public final class HallTrial extends JavaPlugin implements Listener {
    private static final int[] POPULATIONS = {0, 16, 64, 0};
    private final List<Villager> workers = new ArrayList<>();
    private World world;
    private Player player;
    private int stage;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_hall"));
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> world.setTime(3000), 3);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        require(player == null && event.getPlayer().getName().equals("CocoTrial"));
        player = event.getPlayer();
        player.getScheduler().runDelayed(this, task -> {
            player.setInvulnerable(true);
            player.teleportAsync(new Location(world, 400.5, -60, 1544.5)).thenAccept(ok -> {
                if (ok) player.getScheduler().runDelayed(this, ignored -> build(), null, 30);
                else getLogger().severe("hall teleport failed");
            });
        }, null, 10);
    }

    private BlockPos stall(int index) {
        // 先分散到四个象限，再补齐各行。
        int column = index / 4 % 4 + 4 * (index % 2);
        int row = index / 16 + 4 * (index / 2 % 2);
        return new BlockPos(386 + 4 * column, -60, 1530 + 4 * row);
    }

    private void build() {
        for (int i = 0; i < 64; i++) {
            BlockPos pos = stall(i);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 2; dz++) {
                    if (dx == 0 && (dz == 0 || dz == 1)) continue;
                    for (int dy = 0; dy < 3; dy++) {
                        var at = pos.offset(dx, dy, dz);
                        require(Bukkit.isOwnedByCurrentRegion(world, at.getX() >> 4, at.getZ() >> 4));
                        world.getBlockAt(at.getX(), at.getY(), at.getZ()).setType(Material.GLASS);
                    }
                }
            }
            world.getBlockAt(pos.getX(), pos.getY(), pos.getZ() + 1).setType(Material.COMPOSTER);
        }
        prepare();
    }

    private void prepare() {
        if (stage == 3) {
            workers.forEach(Villager::remove);
            workers.clear();
        }
        while (workers.size() < POPULATIONS[stage]) {
            var pos = stall(workers.size());
            var place = new Location(world, pos.getX() + .5, pos.getY(), pos.getZ() + .5);
            workers.add(world.spawn(place, Villager.class, v -> {
                v.setAdult();
                v.setProfession(Villager.Profession.NONE);
            }));
        }
        waitForJobs(0);
    }

    private int working() {
        int confirmed = 0;
        for (int i = 0; i < workers.size(); i++) {
            var worker = workers.get(i);
            require(Bukkit.isOwnedByCurrentRegion(worker) && worker.isValid() && worker.hasAI());
            var job = ((CraftVillager) worker).getHandle().getBrain().getMemory(MemoryModuleType.JOB_SITE);
            if (worker.getProfession() == Villager.Profession.FARMER && job.isPresent()
                    && job.get().pos().equals(stall(i).south())) confirmed++;
        }
        return confirmed;
    }

    private void waitForJobs(int waited) {
        if (working() == workers.size()) {
            player.getScheduler().runDelayed(this, task -> new Sample().begin(), null, 40);
            return;
        }
        if (waited >= 800) throw new IllegalStateException("claimed " + working() + " out of " + workers.size());
        player.getScheduler().runDelayed(this, task -> waitForJobs(waited + 20), null, 20);
    }

    private final class Sample {
        final long[] gaps = new long[120];
        long region;
        long previous;
        int step;

        void begin() {
            require(working() == POPULATIONS[stage]);
            region = TickRegionScheduler.getCurrentRegion().id;
            previous = System.nanoTime();
            player.getScheduler().runAtFixedRate(HallTrial.this, task -> {
                long now = System.nanoTime();
                var here = TickRegionScheduler.getCurrentRegion();
                require(region == here.id);
                gaps[step++] = now - previous;
                previous = now;
                if (step < gaps.length) return;
                task.cancel();
                var report = here.getData().getRegionSchedulingHandle().getTickReport5s(now);
                require(working() == POPULATIONS[stage]);
                Arrays.sort(gaps);
                getLogger().info("HALL_SAMPLE stage=" + stage + " farmers=" + workers.size()
                        + " mspt=" + report.timePerTickData().segmentAll().average() / 1e6
                        + " gap95Ns=" + gaps[113] + " maxNs=" + gaps[119]);
                if (++stage == POPULATIONS.length) getLogger().info("FIELD_DONE hall");
                else prepare();
            }, null, 1, 1);
        }
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalStateException("hall fixture incomplete");
    }
}
