package cn.hotcoco.cocoheart.verify;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.type.Bed;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftVillager;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 父母自己认床、吃面包、繁殖。区分繁殖事件和随后幼年村民加入世界的事件。 */
public final class VillageTrial extends JavaPlugin implements Listener {
    private static final int X = 400;
    private static final int Z = 1544;
    private World world;
    private Player player;
    private List<Villager> parents;
    private Villager baby;
    private int tick;
    private int attempts;
    private int spawns;
    private boolean fed;
    private String phase;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        phase = System.getProperty("cocoheart.regionTrial");
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_village"));
        require(List.of("village", "deny-birth", "deny-breed").contains(phase));
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> world.setTime(100), 2);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        require(player == null && event.getPlayer().getName().equals("CocoTrial"));
        player = event.getPlayer();
        player.getScheduler().runDelayed(this, task -> {
            player.setInvulnerable(true);
            player.teleportAsync(new Location(world, X + 6.5, -60, Z + 0.5)).thenAccept(ok -> {
                if (ok) player.getScheduler().runDelayed(this, ignored -> prepare(), null, 10);
                else getLogger().severe("PLAYER_TRIAL_TELEPORT_FAILED");
            });
        }, null, 5);
    }

    private void prepare() {
        for (int x = -3; x <= 3; x++) {
            for (int z = -2; z <= 3; z++) {
                if (Math.abs(x) != 3 && z != -2 && z != 3) continue;
                for (int y = -60; y <= -58; y++) world.getBlockAt(X + x, y, Z + z).setType(Material.GLASS);
            }
        }
        for (int dx : new int[]{-2, 0, 2}) {
            for (var part : Bed.Part.values()) {
                var bed = (Bed) Bukkit.createBlockData(Material.RED_BED);
                bed.setPart(part);
                bed.setFacing(BlockFace.SOUTH);
                world.getBlockAt(X + dx, -60, Z + (part == Bed.Part.FOOT ? 1 : 2)).setBlockData(bed, false);
            }
        }
        parents = List.of(adult(-1), adult(1));
        player.getScheduler().runAtFixedRate(this, task -> {
            require(++tick < 1700);
            long beds = availableBeds();
            if (tick % 200 == 0) getLogger().info("WORLD_TRIAL tick=" + tick + " free=" + beds + " fed=" + fed);
            if (beds == 1 && !fed && parents.stream().allMatch(this::hasHome)) {
                fed = true;
                for (var parent : parents) parent.getInventory().addItem(new ItemStack(Material.BREAD, 3));
                getLogger().info("WORLD_TRIAL adults=2 beds=3 free=1 bread=6");
            }
            if (attempts > 0) {
                task.cancel();
                require(attempts == 1 && spawns == (phase.equals("deny-breed") ? 0 : 1));
                var living = world.getNearbyEntitiesByType(Villager.class, player.getLocation(), 14);
                boolean adultWait = parents.stream().allMatch(p -> p.getAge() > 5900);
                boolean adultReady = parents.stream().allMatch(p -> p.getAge() == 0);
                boolean ok = phase.equals("village")
                        ? beds == 0 && living.size() == 3 && baby.isValid() && !baby.isAdult() && hasHome(baby) && adultWait
                        : beds == 1 && living.size() == 2 && !baby.isValid() && adultReady;
                getLogger().info("WORLD_TRIAL_DONE village " + (ok ? "PASS" : "FAIL") + " mode=" + phase
                        + " free=" + beds + " live=" + living.size() + " waiting=" + adultWait + " ready=" + adultReady);
            }
        }, null, 1, 1);
    }

    private boolean hasHome(Villager villager) {
        return ((CraftVillager) villager).getHandle().getBrain().getMemory(MemoryModuleType.HOME).isPresent();
    }

    private Villager adult(int dx) {
        return world.spawn(new Location(world, X + dx + 0.5, -60, Z - 0.5), Villager.class, v -> {
            v.setAdult();
            v.setProfession(Villager.Profession.NONE);
        });
    }

    private long availableBeds() {
        return ((CraftWorld) world).getHandle().getPoiManager().getCountInRange(
                type -> type.is(PoiTypes.HOME), new BlockPos(X, -60, Z), 6, PoiManager.Occupancy.HAS_SPACE);
    }

    @EventHandler
    public void breed(EntityBreedEvent event) {
        if (!(event.getEntity() instanceof Villager child)) return;
        require(fed && parents.contains(event.getMother()) && parents.contains(event.getFather()));
        attempts++;
        baby = child;
        if (phase.equals("deny-breed")) event.setCancelled(true);
    }

    @EventHandler
    public void spawn(CreatureSpawnEvent event) {
        if (event.getEntity() != baby || baby == null) return;
        require(event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.BREEDING);
        spawns++;
        if (phase.equals("deny-birth")) event.setCancelled(true);
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalStateException("village fixture incomplete");
    }
}
