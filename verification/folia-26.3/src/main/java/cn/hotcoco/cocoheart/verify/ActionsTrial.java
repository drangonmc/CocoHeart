package cn.hotcoco.cocoheart.verify;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Chest;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.Cow;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 仅供本机白名单服。搭好场地，由回环客户端实际挖放、开箱、移物、攻击和驾驶。 */
public final class ActionsTrial extends JavaPlugin implements Listener {
    private World world;
    private Player player;
    private int broken, placed, hits, joins;
    private Cow target;
    private ChestBoat boat;
    private boolean moved;
    private java.util.UUID cargoId;
    private int accepted;
    private boolean wall;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require(world.getName().equals("cocoheart_trial_actions") && "127.0.0.1".equals(Bukkit.getIp()), "isolated");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        player = event.getPlayer();
        require(player.getName().equals("CocoTrial") && ++joins <= 2, "account");
        if (joins == 2) {
            later(20, () -> {
                require(moved && player.getLocation().getBlockX() == 1200 && amount(Material.EMERALD) == 13
                        && amount(Material.STONE) == 3 && !player.isInsideVehicle(), "rejoin");
                player.teleportAsync(at(598, 8)).thenAccept(ok -> {
                    require(ok, "return to cargo");
                    later(25, () -> {
                        var matches = world.getNearbyEntities(at(598, 8), 9, 7, 6).stream()
                                .filter(ChestBoat.class::isInstance).map(ChestBoat.class::cast).toList();
                        require(matches.size() == 1 && matches.getFirst().getUniqueId().equals(cargoId)
                                && matches.getFirst().getPassengers().isEmpty(), "return to unique boat");
                        var stack = matches.getFirst().getInventory().getItem(4);
                        require(stack != null && stack.getType() == Material.DIAMOND && stack.getAmount() == 17, "reloaded cargo");
                        getLogger().info("ACTIONS_DONE reconnect=1 emeralds=13 stones=3 boat=1 diamonds=17");
                    });
                });
            });
            return;
        }
        later(10, () -> player.teleportAsync(at(40, 8)).thenAccept(ok -> {
            require(ok, "start");
            later(25, this::build);
        }));
    }

    private void build() {
        player.setInvulnerable(true);
        player.getInventory().setHeldItemSlot(0);
        player.getInventory().setItem(0, new ItemStack(Material.STONE, 8));
        world.getBlockAt(40, -60, 9).setType(Material.TORCH);
        world.getBlockAt(42, -60, 8).setType(Material.CHEST);
        chest().getBlockInventory().setItem(0, new ItemStack(Material.EMERALD, 13));
        target = world.spawn(at(38, 8), Cow.class, cow -> cow.setAI(false));
        getLogger().info("ACTIONS_START target=" + target.getEntityId());
        waitInputs(0);
    }

    private Chest chest() {
        return (Chest) world.getBlockAt(42, -60, 8).getState();
    }

    private Location at(int x, int z) {
        return new Location(world, x + .5, -60, z + .5, -90f, 0);
    }

    private void later(long ticks, Runnable action) {
        player.getScheduler().runDelayed(this, task -> action.run(), null, ticks);
    }

    private int amount(Material material) {
        return player.getInventory().all(material).values().stream().mapToInt(ItemStack::getAmount).sum();
    }

    @EventHandler(ignoreCancelled = true)
    public void broken(BlockBreakEvent event) {
        broken++;
    }

    @EventHandler(ignoreCancelled = true)
    public void placed(BlockPlaceEvent event) {
        placed++;
    }

    @EventHandler(ignoreCancelled = true)
    public void attacked(EntityDamageByEntityEvent event) {
        if (event.getEntity() == target && event.getDamager() == player) hits++;
    }

    private void waitInputs(int waited) {
        if (waited > 200) throw new IllegalStateException("incomplete break=" + broken + " place=" + placed
                + " emeralds=" + amount(Material.EMERALD) + " hits=" + hits);
        if (hits == 0 || amount(Material.EMERALD) == 0) {
            later(2, () -> waitInputs(waited + 2));
            return;
        }
        require(hits == 1 && broken == 1 && placed == 5 && world.getBlockAt(40, -60, 9).isEmpty(), "actions");
        for (int x = 38; x <= 42; x++) require(world.getBlockAt(x, -60, 10).getType() == Material.STONE, "bridge");
        require(amount(Material.STONE) == 3 && amount(Material.EMERALD) == 13 && chest().getBlockInventory().isEmpty(), "ownership");
        getLogger().info("ACTIONS_CHECK broken=1 placed=5 hits=1 emeralds=13");
        player.teleportAsync(at(512, 8)).thenAccept(ok -> {
            require(ok, "track");
            later(40, this::ride);
        });
    }

    private void ride() {
        for (int x = 508; x < 605; x++) for (int z = 6; z <= 10; z++) world.getBlockAt(x, -61, z).setType(Material.BLUE_ICE, false);
        wall = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("wall.trial"));
        if (wall) world.getBlockAt(519, -60, 8).setType(Material.STONE, false);
        boat = (ChestBoat) world.spawnEntity(at(512, 8), EntityType.OAK_CHEST_BOAT);
        cargoId = boat.getUniqueId();
        boat.getInventory().setItem(4, new ItemStack(Material.DIAMOND, 17));
        require(boat.addPassenger(player), "board");
        later(10, () -> {
            getLogger().info("ACTIONS_RIDE");
            watch(0);
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void movement(org.bukkit.event.player.PlayerMoveEvent event) {
        if (event.getPlayer() != player || boat == null || !player.isInsideVehicle()
                || event instanceof org.bukkit.event.player.PlayerTeleportEvent) return;
        accepted++;
        getLogger().info("RIDE_POSITION index=" + accepted + " x=" + event.getTo().getX()
                + " actual=" + boat.getLocation().getX() + " tick=" + boat.getTicksLived());
    }

    private void watch(int steps) {
        if (steps < 40) {
            var here = boat.getLocation();
            var nearby = world.getNearbyEntities(here, 5, 2, 2).stream()
                    .filter(entity -> entity != player && entity != boat).map(e -> e.getType().name()).toList();
            getLogger().info("RIDE_TICK " + steps + " x=" + here.getX() + " y=" + here.getY() + " nearby=" + nearby);
        }
        if (wall && accepted == 1) {
            require(Math.abs(boat.getLocation().getX() - 516.1) < 0.01 && player.getVehicle() == boat,
                    "collision lost rider or crossed wall");
            if (steps >= 18) {
                require(boat.getInventory().getItem(4).getAmount() == 17, "lost cargo on correction");
                world.getBlockAt(519, -60, 8).setType(Material.AIR, false);
                wall = false;
                getLogger().info("ACTIONS_TRACK_CLEAR");
            }
        }
        if (steps == 9 && java.nio.file.Files.isRegularFile(java.nio.file.Path.of("stall.trial"))) {
            // 只在隔离测试世界模拟该地区一次 350 毫秒的长停顿，客户端照常驾驶。
            try {
                Thread.sleep(350);
                getLogger().info("ACTIONS_STALL 350");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(ex);
            }
        }
        if (steps > 150) throw new IllegalStateException("boat stopped at " + boat.getLocation());
        require(player.getVehicle() == boat && boat.getPassengers().size() == 1, "lost passenger");
        if (boat.getLocation().getX() < 598.7) {
            later(1, () -> watch(steps + 1));
            return;
        }
        require(boat.getInventory().getItem(4).getType() == Material.DIAMOND
                && boat.getInventory().getItem(4).getAmount() == 17, "cargo");
        require(player.leaveVehicle(), "leave");
        getLogger().info("ACTIONS_LANDED diamonds=17 ticks=" + steps);
        player.teleportAsync(at(1200, 8)).thenAccept(ok -> {
            require(ok, "travel");
            later(10, () -> {
                moved = true;
                getLogger().info("ACTIONS_REJOIN");
            });
        });
    }

    private static void require(boolean value, String what) {
        if (!value) throw new IllegalStateException("Action mismatch " + what);
    }
}
