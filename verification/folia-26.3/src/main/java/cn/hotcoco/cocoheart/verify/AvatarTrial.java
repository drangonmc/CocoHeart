package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** 独立的图形客户端。只给一次起点传送和两段推力，后续位置均由客户端回传。 */
public final class AvatarTrial extends JavaPlugin implements Listener {
    private final boolean natural = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("natural.trial"));
    private final int altitude = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("high.trial")) ? 158 : 112;
    private final boolean ground = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("ground.trial"));
    private final boolean settle = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("settle.trial"));
    private final boolean turn = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("turn.trial"));
    private final AtomicInteger holes = new AtomicInteger();
    private final AtomicInteger ridges = new AtomicInteger();
    private static final int HILLS = 42;
    private int moves;
    private final AtomicInteger joined = new AtomicInteger();

    @Override
    public void onEnable() {
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !"avatar".equals(System.getProperty("cocoheart.regionTrial"))
                || !Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_avatar")) {
            throw new IllegalStateException("isolated test only");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void move(PlayerMoveEvent event) {
        if (event.hasChangedPosition()) moves++;
    }

    @EventHandler
    public void joined(PlayerJoinEvent event) {
        Player pilot = event.getPlayer();
        if (!"CocoView".equals(pilot.getName()) || joined.incrementAndGet() != 1) throw new IllegalStateException("actor");
        if (java.nio.file.Files.isRegularFile(java.nio.file.Path.of("relief.trial"))) {
            // 两段各七个区块长，三个区块宽。阶梯和凸起与地面同色，遮挡单独测。
            var world = pilot.getWorld();
            for (int step = 0; step < 14; step++) {
                for (int cross = -1; cross <= 1; cross++) {
                    int a = step < 7 ? 55 + step : 62 + cross;
                    int b = step < 7 ? cross : 3 + step - 7;
                    Bukkit.getRegionScheduler().run(this, world, a, b, task -> {
                        if (!Bukkit.isOwnedByCurrentRegion(world, a, b)) throw new IllegalStateException("relief owner");
                        for (int i = 0; i < 16; i++) for (int j = 0; j < 16; j++) {
                            int x = 16 * a + i, z = 16 * b + j;
                            int height = 1 + (int) (5 * (1 + Math.sin(x * .15) * Math.cos(z * .14)));
                            for (int y = 1; y <= height; y++) {
                                world.getBlockAt(x, -64 + y, z).setType(Material.LIME_CONCRETE, false);
                            }
                        }
                        ridges.incrementAndGet();
                    });
                }
            }
        }
        boolean cover = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("cover.trial"));
        if (ground && (cover || java.nio.file.Files.isRegularFile(java.nio.file.Path.of("hole.trial")))) {
            // 对照用的两个空区块由各自地区处理。已有地面与自然缺口分开核对。
            for (int chunk : new int[]{56, 57}) {
                var world = pilot.getWorld();
                Bukkit.getRegionScheduler().run(this, world, chunk, 0, task -> {
                    if (!Bukkit.isOwnedByCurrentRegion(world, chunk, 0)) throw new IllegalStateException("hole owner");
                    for (int x = 0; x < 16; x++) for (int z = 0; z < 16; z++) {
                        var block = world.getBlockAt(16 * chunk + x, -64, z);
                        if (block.getType() != Material.LIME_CONCRETE) throw new IllegalStateException("wrong test floor");
                        if (cover) {
                            world.getBlockAt(16 * chunk + x, -57, z).setType(Material.RED_CONCRETE, false);
                        } else block.setType(Material.AIR, false);
                    }
                    holes.incrementAndGet();
                });
            }
        }
        pilot.setInvulnerable(true);
        pilot.setGravity(false);
        pilot.getInventory().setChestplate(new ItemStack(Material.ELYTRA));
        pilot.getScheduler().runDelayed(this, task -> pilot.teleportAsync(
                new Location(pilot.getWorld(), 800.5, natural ? altitude : ground ? -29 : 170, 8.5, -90, turn ? -25 : ground ? 38 : 0)).thenAccept(ok -> {
            if (!ok) throw new IllegalStateException("teleport");
            if (turn) pilot.getScheduler().runDelayed(this, job -> look(pilot, -90), null, settle ? 230 : 78);
            pilot.getScheduler().runDelayed(this, job -> glide(pilot), null, settle ? 285 : 120);
        }), null, 40);
    }

    private void look(Player pilot, float yaw) {
        if (!Bukkit.isOwnedByCurrentRegion(pilot)) throw new IllegalStateException("owner");
        var user = ((org.bukkit.craftbukkit.entity.CraftPlayer) pilot).getHandle();
        user.connection.send(new net.minecraft.network.protocol.game.ClientboundPlayerRotationPacket(yaw, false, 38, false));
    }

    private void glide(Player pilot) {
        if ((java.nio.file.Files.isRegularFile(java.nio.file.Path.of("hole.trial")) || java.nio.file.Files.isRegularFile(java.nio.file.Path.of("cover.trial"))) && holes.get() != 2) {
            throw new IllegalStateException("control missing");
        }
        if (java.nio.file.Files.isRegularFile(java.nio.file.Path.of("relief.trial"))) {
            if (ridges.get() != HILLS) throw new IllegalStateException("incomplete relief");
            getLogger().info("AVATAR_RELIEF " + ridges.get());
        }
        if (natural) getLogger().info("AVATAR_NATURAL seed=" + pilot.getWorld().getSeed() + " altitude=" + altitude);
        int[] steps = {0};
        double[] origin = {pilot.getX(), pilot.getZ()};
        moves = 0;
        pilot.setGliding(true);
        getLogger().info("AVATAR_START " + System.currentTimeMillis());
        pilot.getScheduler().runAtFixedRate(this, job -> {
            if (!Bukkit.isOwnedByCurrentRegion(pilot)) throw new IllegalStateException("owner");
            int step = steps[0]++;
            if (turn && step == 100) look(pilot, 0);
            if (step < 200 && step % 3 == 0) {
                pilot.setVelocity(step < 100 ? new Vector(1.9, 0, 0) : new Vector(0, 0, 1.9));
            }
            if (step % 20 == 0) {
                getLogger().info("AVATAR_SAMPLE " + step + " " + TickRegionScheduler.getCurrentRegion().id + " "
                        + pilot.getLocation().getBlockX() + " " + pilot.getLocation().getBlockZ() + " " + pilot.getPing());
            }
            if (step == 200) {
                job.cancel();
                int dx = (int) (pilot.getX() - origin[0]);
                int dz = (int) (pilot.getZ() - origin[1]);
                boolean pass = dx > 70 && dz > 70 && moves > 80;
                getLogger().info("AVATAR_END " + System.currentTimeMillis() + " dx=" + dx + " dz=" + dz + " moves=" + moves);
                getLogger().info("AVATAR_DONE " + (pass ? "PASS" : "FAIL"));
            }
        }, null, 1, 1);
    }
}
