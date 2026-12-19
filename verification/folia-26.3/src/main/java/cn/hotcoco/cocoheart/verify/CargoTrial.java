package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 载货车船，可选让猪坐船。通过普通传送接口移动，分别只保存出发地或目的地。 */
public final class CargoTrial extends JavaPlugin implements org.bukkit.event.Listener {
    private final boolean nearBoat = Boolean.getBoolean("trial.nearBoat");
    private final boolean leaveFirst = Boolean.getBoolean("trial.leaveFirst");
    private final boolean boardLater = Boolean.getBoolean("trial.boardLater");
    private final boolean animal = Boolean.getBoolean("trial.pig");
    private String phase;
    private World overworld;
    private World end;
    private final AtomicInteger steps = new AtomicInteger();

    @Override
    public void onEnable() {
        overworld = Bukkit.getWorlds().getFirst();
        end = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.THE_END)
                .findFirst().orElseThrow();
        phase = System.getProperty("cocoheart.cargo", "");
        if (!overworld.getName().equals("cocoheart_trial_cargo") || !Bukkit.getIp().equals("127.0.0.1")
                || !List.of("seed", "source", "target", "flight", "shutdown", "shuttle", "cross", "local", "read").contains(phase)) {
            throw new IllegalStateException("not an isolated test");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> {
            overworld.setChunkForceLoaded(0, 0, true);
            overworld.setChunkForceLoaded(1, 0, true);
            end.setChunkForceLoaded(8, 0, true);
            if (phase.equals("read")) {
                inspectLater(overworld, 0);
                inspectLater(overworld, 1);
                inspectLater(end, 8);
            } else {
                Bukkit.getRegionScheduler().runDelayed(this, overworld, 0, 0, ignored -> {
                    if (phase.equals("seed")) setup();
                    else if (phase.equals("shutdown")) holdDestination();
                    else if (phase.equals("shuttle")) shuttle();
                    else if (phase.equals("cross") || phase.equals("local")) cross();
                    else transfer();
                }, 25);
            }
        }, 3);
    }

    private void setup() {
        for (boolean boat : new boolean[] {true, false}) {
            var type = boat ? EntityType.OAK_CHEST_BOAT : EntityType.CHEST_MINECART;
            Entity entity = overworld.spawnEntity(new Location(overworld, boat ? 4.5 : 10.5, -60, 8.5), type);
            entity.setGravity(false);
            entity.setInvulnerable(true);
            var cargo = ((InventoryHolder) entity).getInventory();
            cargo.setItem(5, new ItemStack(boat ? Material.DIAMOND : Material.EMERALD, boat ? 17 : 23));
            if (animal && boat) {
                var point = boardLater ? entity.getLocation().add(3, 0, 0) : entity.getLocation();
                var pig = (org.bukkit.entity.Pig) overworld.spawnEntity(point, EntityType.PIG);
                pig.setAI(false);
                pig.setInvulnerable(true);
                pig.setPersistent(true);
                pig.setRemoveWhenFarAway(false);
                if (boardLater) getLogger().info("CARGO_WAITING " + pig.getUniqueId());
                else if (!entity.addPassenger(pig)) throw new IllegalStateException("failed to mount pig");
            }
            record(entity);
        }
        finish();
    }

    // 让关服路径接手已经出发的船。阻塞只发生在测试服的末地，最长四秒。
    private void holdDestination() {
        Bukkit.getRegionScheduler().run(this, end, 8, 0, ignored -> {
            end.getChunkAt(8, 0);
            Bukkit.getRegionScheduler().run(this, overworld, 0, 0, next -> {
                for (var entity : overworld.getChunkAt(0, 0).getEntities()) {
                    if (!(entity instanceof ChestBoat)) continue;
                    entity.teleportAsync(new Location(end, 132.5, 105, 8.5));
                    save(overworld, 0);
                    finish();
                }
            });
            try {
                Thread.sleep(4000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private void cross() {
        for (var entity : overworld.getChunkAt(0, 0).getEntities()) {
            if (!(entity instanceof ChestBoat)) continue;
            Runnable done = () -> {
                record(entity);
                save(overworld, 0);
                finish();
            };
            if (phase.equals("cross")) {
                var handle = ((org.bukkit.craftbukkit.entity.CraftEntity) entity).getHandle();
                handle.setPos(26.5, -60, 8.5);
                handle.repositionAllPassengers(false);
                done.run();
            } else {
                var result = entity.teleportAsync(new Location(overworld, 26.5, -60, 8.5));
                if (!result.isDone() || !Boolean.TRUE.equals(result.getNow(false))) {
                    throw new IllegalStateException("expected synchronous local path");
                }
                done.run();
            }
            return;
        }
        throw new IllegalStateException("missing boat");
    }

    private void shuttle() {
        for (var entity : overworld.getChunkAt(0, 0).getEntities()) {
            if (!(entity instanceof StorageMinecart)) continue;
            var cart = (net.minecraft.world.entity.vehicle.minecart.AbstractMinecartContainer)
                    ((org.bukkit.craftbukkit.entity.CraftEntity) entity).getHandle();
            // 在不通知菜单的情况下原地改变数量，最后一次改动后仍要读到最新货物。
            for (int i = 0; i < 257; ++i) {
                if (i == 100) cart.getItem(5).setCount(19);
                if (i == 233) cart.getItem(5).setCount(21);
                cart.setPos(i % 2 == 0 ? 24.5 : 10.5, -60, 8.5);
            }
            record(entity);
            save(overworld, 0);
            getLogger().info("CARGO_SHUTTLE changes=2 crossings=257");
            finish();
            return;
        }
        throw new IllegalStateException("missing cart");
    }

    private void transfer() {
        if (leaveFirst) {
            var entities = java.util.Arrays.asList(overworld.getChunkAt(0, 0).getEntities());
            var boat = entities.stream().filter(ChestBoat.class::isInstance).findFirst().orElseThrow();
            var pig = boat.getPassengers().getFirst();
            if (!(pig instanceof org.bukkit.entity.Pig) || !boat.removePassenger(pig) || pig.getVehicle() != null) {
                throw new IllegalStateException("leaving failed");
            }
            getLogger().info("CARGO_LEFT " + pig.getUniqueId());
            if (Boolean.getBoolean("trial.walk")) {
                var handle = ((org.bukkit.craftbukkit.entity.CraftEntity) pig).getHandle();
                handle.setPos(21.5, -60, 10.5);
                if (pig.getLocation().getBlockX() != 21) throw new IllegalStateException("not moved");
                getLogger().info("CARGO_WALKED " + pig.getUniqueId());
            } else if (Boolean.getBoolean("trial.remove")) {
                pig.remove();
                if (pig.isValid()) throw new IllegalStateException("not removed");
                getLogger().info("CARGO_REMOVED " + pig.getUniqueId());
            } else {
                var handle = ((org.bukkit.craftbukkit.entity.CraftEntity) pig).getHandle();
                if (nearBoat) handle.setPos(4.5, -60, 8.5);
                else handle.setPos(9.5, -60, 11.5);
                getLogger().info("CARGO_ASHORE " + pig.getUniqueId());
            }
        }
        if (boardLater) {
            var entities = java.util.Arrays.asList(overworld.getChunkAt(0, 0).getEntities());
            var boat = entities.stream().filter(ChestBoat.class::isInstance).findFirst().orElseThrow();
            var pig = entities.stream().filter(org.bukkit.entity.Pig.class::isInstance).findFirst().orElseThrow();
            if (!boat.addPassenger(pig) || pig.getVehicle() != boat) throw new IllegalStateException("boarding failed");
            getLogger().info("CARGO_BOARDED " + pig.getUniqueId());
        }
        for (Entity entity : overworld.getChunkAt(0, 0).getEntities()) {
            if (!(entity instanceof ChestBoat || entity instanceof StorageMinecart)) continue;
            if (phase.equals("flight") && !(entity instanceof ChestBoat)) continue;
            var target = entity instanceof ChestBoat
                    ? new Location(end, 132.5, 105, 8.5) : new Location(overworld, 24.5, -60, 8.5);
            entity.teleportAsync(target).thenAccept(ok -> {
                if (!ok) return;
                entity.getScheduler().runDelayed(this, task -> {
                    record(entity);
                    if (phase.equals("target")) save(entity.getWorld(), entity.getLocation().getBlockX() >> 4);
                    if (steps.incrementAndGet() == 2) {
                        Bukkit.getRegionScheduler().run(CargoTrial.this, overworld, 0, 0, ignored -> {
                            if (phase.equals("source")) save(overworld, 0);
                            finish();
                        });
                    }
                }, null, 4);
            });
        }
    }

    @org.bukkit.event.EventHandler
    public void boarded(org.bukkit.event.entity.EntityMountEvent event) {
        if (phase.equals("read") && event.getMount() instanceof ChestBoat
                && event.getEntity() instanceof org.bukkit.entity.Pig pig) {
            getLogger().info("CARGO_NEW_MOUNT " + pig.getUniqueId());
        }
    }

    @org.bukkit.event.EventHandler
    public void departed(com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent event) {
        if (!phase.equals("flight") || event.getWorld() != overworld || !(event.getEntity() instanceof ChestBoat)) {
            return;
        }
        var handle = ((org.bukkit.craftbukkit.entity.CraftEntity) event.getEntity()).getHandle();
        if (handle.getRemovalReason() != net.minecraft.world.entity.Entity.RemovalReason.CHANGED_DIMENSION) return;
        save(overworld, 0);
        try {
            var level = ((CraftWorld) overworld).getHandle();
            var file = MoonriseRegionFileIO.getControllerFor(level, MoonriseRegionFileIO.RegionFileType.ENTITY_DATA);
            var tag = file.getCache().read(new net.minecraft.world.level.ChunkPos(0, 0));
            if (tag == null) throw new IllegalStateException("missing stationary minecart");
            boolean cart = false;
            for (var entry : tag.getListOrEmpty("Entities")) {
                var data = (net.minecraft.nbt.CompoundTag) entry;
                if (data.read("UUID", net.minecraft.core.UUIDUtil.CODEC).filter(handle.getUUID()::equals).isPresent()) {
                    throw new IllegalStateException("boat still stored at origin");
                }
                cart |= "minecraft:chest_minecart".equals(data.getStringOr("id", ""));
            }
            if (!cart) throw new IllegalStateException("origin not verified");
            getLogger().info("CARGO_BETWEEN_WORLDS");
            finish();
            Thread.sleep(2500); // 仅测试进程。在离开事件返回前由控制器中断，错过即失败。
        } catch (java.io.IOException | InterruptedException failure) {
            throw new IllegalStateException(failure);
        }
        throw new IllegalStateException("missed interruption");
    }

    private static void save(World world, int x) {
        var level = ((CraftWorld) world).getHandle();
        level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(x, 0).save(false);
        MoonriseRegionFileIO.flush(level);
    }

    private void inspectLater(World world, int x) {
        Bukkit.getRegionScheduler().runDelayed(this, world, x, 0, task -> {
            for (var entity : world.getChunkAt(x, 0).getEntities()) {
                if (entity instanceof ChestBoat || entity instanceof StorageMinecart) record(entity);
                if (animal && entity instanceof org.bukkit.entity.Pig) {
                    getLogger().info("CARGO_PIG " + entity.getUniqueId() + " " + world.getEnvironment() + " " + x
                            + " " + (entity.getVehicle() instanceof ChestBoat));
                }
            }
            getLogger().info("CARGO_READ " + world.getEnvironment() + " " + x);
            if (steps.incrementAndGet() == 3) finish();
        }, 30);
    }

    private void record(Entity entity) {
        if (animal && entity instanceof ChestBoat) {
            var riders = entity.getPassengers();
            String passenger = riders.size() == 1 && riders.getFirst() instanceof org.bukkit.entity.Pig
                    ? riders.getFirst().getUniqueId().toString() : "absent";
            getLogger().info("CARGO_RIDER " + passenger);
        }
        var cargo = ((InventoryHolder) entity).getInventory();
        var stack = cargo.getItem(5);
        if (stack == null || cargo.getContents().length == 0) throw new IllegalStateException("missing cargo");
        for (int i = 0; i < cargo.getSize(); i++) {
            if (i != 5 && cargo.getItem(i) != null) throw new IllegalStateException("unexpected cargo");
        }
        getLogger().info("CARGO " + entity.getType() + " " + entity.getUniqueId() + " "
                + entity.getWorld().getEnvironment() + " " + (entity.getLocation().getBlockX() >> 4) + " "
                + stack.getType() + " " + stack.getAmount());
    }

    private void finish() {
        getLogger().info("CARGO_DONE " + phase);
    }
}
