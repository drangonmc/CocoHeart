package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftVillager;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Monster;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.event.entity.VillagerReplenishTradeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** 让正常世界更新负责认领职业、补货、生成与消失。观察时不手动调用这些更新。 */
public final class EcologyTrial extends JavaPlugin {
    private static final int Z = 1544;
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger done = new AtomicInteger();
    private final Site west = new Site(-632, "CocoWest");
    private final Site east = new Site(648, "CocoEast");
    private World world;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && "cocoheart_trial_ecology".equals(world.getName()), "test world");
        Bukkit.getPluginManager().registerEvents(west, this);
        Bukkit.getPluginManager().registerEvents(east, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> world.setTime(3000), 2);
    }

    private final class Site implements Listener {
        private final AtomicInteger natural = new AtomicInteger();
        private final int x;
        private final String name;
        private long region;
        private List<Item> items;
        private List<ExperienceOrb> orbs;
        private Player player;

        // 事件会发给两边的监听器，只比较对象身份，不从另一边读取实体数据。
        private volatile Villager villager;
        private Zombie near;
        private volatile Zombie far;
        private Zombie kept;
        private int replenished;
        private int despawns;
        private int tick;
        private boolean sold;
        private boolean worked;

        Site(int x, String name) {
            this.x = x;
            this.name = name;
        }

        @EventHandler
        public void join(PlayerJoinEvent event) {
            if (!event.getPlayer().getName().equals(name)) return;
            require(player == null, "duplicate player");
            player = event.getPlayer();
            player.getScheduler().runDelayed(EcologyTrial.this, task -> {
                player.setInvulnerable(true);
                player.teleportAsync(new Location(world, x + 6.5, -60, Z + 0.5)).thenAccept(ok -> {
                    if (ok) {
                        player.getScheduler().runDelayed(EcologyTrial.this, ignored -> prepare(), null, 8);
                    } else {
                        getLogger().severe("PLAYER_TRIAL_TELEPORT_FAILED");
                    }
                });
            }, null, 5);
        }

        private void prepare() {
            region = TickRegionScheduler.getCurrentRegion().id;
            // 让真正的世界更新自行完成两堆物品和两颗经验球的合并。
            var point = new Location(world, x + 4.5, -60, Z + 12.5);
            items = List.of(drop(point, 5), drop(point, 11));
            point.add(4, 0, 0);
            orbs = List.of(orb(point), orb(point));
            require(items.stream().allMatch(Item::isValid) && orbs.stream().allMatch(ExperienceOrb::isValid), "spawn");

            // 只有一个空闲堆肥桶，村民在旁边有一格站位，围墙隔开之后的夜间怪物。
            for (int dx = -1; dx <= 2; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if ((dx == 0 || dx == 1) && dz == 0) continue;
                    for (int dy = 0; dy <= 2; dy++) {
                        world.getBlockAt(x + dx, -60 + dy, Z + dz).setType(Material.GLASS);
                    }
                }
            }
            world.getBlockAt(x + 1, -60, Z).setType(Material.COMPOSTER);
            villager = world.spawn(new Location(world, x + 0.5, -60, Z + 0.5), Villager.class, entity -> {
                entity.setAdult();
                entity.setProfession(Villager.Profession.NONE);
            });
            player.getScheduler().runAtFixedRate(EcologyTrial.this, task -> {
                if (observe()) task.cancel();
            }, null, 1, 1);
        }

        private Item drop(Location location, int count) {
            var item = world.dropItem(location, new ItemStack(Material.DIAMOND, count));
            item.setVelocity(new Vector());
            return item;
        }

        private ExperienceOrb orb(Location location) {
            return world.spawn(location, ExperienceOrb.class, orb -> {
                orb.setExperience(3);
                orb.setVelocity(new Vector());
            });
        }

        private void verifyMerges() {
            var left = items.stream().filter(Item::isValid).toList();
            var xp = orbs.stream().filter(ExperienceOrb::isValid).toList();
            require(left.size() == 1 && left.getFirst().getItemStack().getType() == Material.DIAMOND
                    && left.getFirst().getItemStack().getAmount() == 16, "item merge mismatch");
            require(xp.size() == 1 && xp.getFirst().getExperience() == 3 && xp.getFirst().getCount() == 2,
                    "orb merge mismatch");
        }

        private Zombie zombie(int y, boolean persistent) {
            return world.spawn(new Location(world, x + 9.5, y, Z + 1.5), Zombie.class, entity -> {
                entity.setShouldBurnInDay(false);
                entity.setGravity(false);
                entity.setAI(false);
                entity.setPersistenceRequired(persistent);
            });
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void spawned(CreatureSpawnEvent event) {
            if (event.getEntity().getWorld() == world && event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.NATURAL
                    && event.getEntity() instanceof Monster && Math.abs(event.getLocation().getBlockX() - x) < 128
                    && Math.abs(event.getLocation().getBlockZ() - Z) < 128) {
                natural.incrementAndGet();
            }
        }

        @EventHandler
        public void removed(EntityRemoveEvent event) {
            if (event.getEntity() == far && event.getCause() == EntityRemoveEvent.Cause.DESPAWN) despawns++;
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void restock(VillagerReplenishTradeEvent event) {
            if (event.getEntity() == villager && sold) replenished++;
        }

        private boolean observe() {
            tick++;
            require(villager.isValid(), "villager disappeared");
            var farmer = ((CraftVillager) villager).getHandle();
            if (tick % 200 == 0) {
                getLogger().info("WORLD_TRIAL " + name + " tick=" + tick + " time=" + world.getTime() + " claimed=" + sold
                        + " restocks=" + farmer.numberOfRestocksToday + " natural=" + natural.get());
            }
            require(tick < 1350, "work or natural spawn not observed");
            if (!sold && villager.getProfession() == Villager.Profession.FARMER) {
                var site = farmer.getBrain().getMemory(MemoryModuleType.JOB_SITE).orElseThrow();
                require(site.pos().equals(new net.minecraft.core.BlockPos(x + 1, -60, Z)), "wrong composter");
                var offer = farmer.getOffers().getFirst();
                offer.setToOutOfStock();
                require(offer.isOutOfStock(), "offer still available");
                sold = true;
                getLogger().info("WORLD_TRIAL " + name + " farmer claimed composter and trade exhausted tick=" + tick);
            }
            if (sold && !worked && replenished > 0) {
                require(farmer.getOffers().getFirst().getUses() == 0 && farmer.numberOfRestocksToday == 1
                        && farmer.getBrain().getMemory(MemoryModuleType.JOB_SITE).isPresent(), "restock mismatch");
                worked = true;
                getLogger().info("WORLD_TRIAL " + name + " restock tick=" + tick + " uses=0 restocks=1");
                near = zombie(-60, false);
                far = zombie(100, false);
                kept = zombie(100, true);
                require(near.isValid() && far.isValid() && kept.isValid(), "missing spawn");
                if (ready.incrementAndGet() == 2) {
                    require(west.region != east.region, "expected two independent regions");
                    Bukkit.getGlobalRegionScheduler().execute(EcologyTrial.this, () -> world.setTime(18000));
                }
            }
            if (!worked || natural.get() == 0 || world.getTime() < 18000 || despawns == 0) return false;
            require(despawns == 1 && !far.isValid() && near.isValid() && kept.isValid(), "despawn mismatch");
            require(region == TickRegionScheduler.getCurrentRegion().id, "unexpected region change");
            verifyMerges();
            getLogger().info("WORLD_TRIAL " + name + " region=" + region + " natural=" + natural.get()
                    + " near=kept far=despawned persistent=kept restocks=1 diamonds=16 xp=6");
            if (done.incrementAndGet() == 2) {
                getLogger().info("WORLD_TRIAL_DONE ecology PASS regions=2");
            }
            return true;
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
