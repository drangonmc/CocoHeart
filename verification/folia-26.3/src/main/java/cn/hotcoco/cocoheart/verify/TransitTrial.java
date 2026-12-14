package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/** 两端分别交给自己的地区读取。只交接数字与身份，绝不在远端直接访问实体。 */
public final class TransitTrial extends JavaPlugin {
    private static final int Z = 96;
    private static final int ROUNDS = 3;
    private final List<Site> sites = List.of(new Site(-40), new Site(40));
    private final AtomicInteger ready = new AtomicInteger();
    private World world;
    private boolean restart;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_transit"), "test world");
        restart = "read".equals(System.getProperty("cocoheart.regionTrial"));
        Bukkit.getGlobalRegionScheduler().runDelayed(this, task -> load(restart ? ROUNDS : 0), 3);
    }

    private void load(int round) {
        for (Site site : sites) {
            site.hold(true);
            Bukkit.getRegionScheduler().runDelayed(this, world, site.x, Z, task -> {
                if (round == 0) site.seed();
                Bukkit.getRegionScheduler().runDelayed(this, world, site.x, Z, ignored -> site.inspect(round), 25);
            }, 12);
        }
    }

    private void unload(int round) {
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            sites.forEach(site -> site.hold(false));
            var holders = ((CraftWorld) world).getHandle().moonrise$getChunkTaskScheduler().chunkHolderManager;
            var polls = new AtomicInteger();
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
                require(polls.incrementAndGet() < 300, "unload timeout");
                for (var site : sites) {
                    if (holders.getChunkHolder(site.x, Z) != null || holders.getChunkHolder(site.x + 1, Z) != null) return;
                }
                task.cancel();
                getLogger().info("WORLD_TRIAL unloaded=4 round=" + round);
                load(round + 1);
            }, 2, 2);
        });
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new IllegalStateException(reason);
    }

    private final class Site {
        private final int x;
        private final Map<String, UUID> expected = new TreeMap<>();
        private long owner;

        Site(int x) {
            this.x = x;
        }

        private void hold(boolean enabled) {
            world.setChunkForceLoaded(x, Z, enabled);
            world.setChunkForceLoaded(x + 1, Z, enabled);
        }

        private Location at(double dx) {
            return new Location(world, x * 16 + dx, -60, Z * 16 + 8.5);
        }

        private void seed() {
            expected.put("villager", world.spawn(at(3.5), Villager.class, villager -> {
                villager.setAI(false);
                villager.setAdult();
                villager.setProfession(Villager.Profession.FARMER);
                villager.setVillagerExperience(x < 0 ? 11 : 17);
            }).getUniqueId());
            // 从边界前出发，让游戏物理把物品带进相邻区块。
            Item drop = world.dropItem(at(15.85).add(0, 1, 0), new ItemStack(Material.DIAMOND, x < 0 ? 7 : 9));
            drop.setVelocity(new Vector(0.55, 0, 0));
            expected.put("drop", drop.getUniqueId());
            expected.put("orb", world.spawn(at(7.5), ExperienceOrb.class, orb -> {
                orb.setExperience(x < 0 ? 5 : 7);
                orb.setCount(3);
                orb.setVelocity(new Vector());
            }).getUniqueId());
            if (x < 0) {
                expected.put("sheep", world.spawn(at(11.5), Sheep.class, sheep -> {
                    sheep.setAI(false);
                    sheep.setAdult();
                    sheep.setColor(DyeColor.CYAN);
                }).getUniqueId());
            }
        }

        private void inspect(int round) {
            owner = TickRegionScheduler.getCurrentRegion().id;
            Map<String, UUID> seen = new TreeMap<>();
            for (int dx = 0; dx < 2; dx++) {
                for (Entity entity : world.getChunkAt(x + dx, Z).getEntities()) {
                    String type;
                    if (entity instanceof Villager farmer) {
                        type = "villager";
                        require(dx == 0 && farmer.getProfession() == Villager.Profession.FARMER
                                && farmer.getVillagerExperience() == (x < 0 ? 11 : 17), "farmer changed");
                    } else if (entity instanceof Item item) {
                        type = "drop";
                        require(dx == 1 && item.getItemStack().getType() == Material.DIAMOND
                                && item.getItemStack().getAmount() == (x < 0 ? 7 : 9), "drop changed or did not cross");
                    } else if (entity instanceof ExperienceOrb orb) {
                        type = "orb";
                        require(dx == 0 && orb.getExperience() == (x < 0 ? 5 : 7) && orb.getCount() == 3, "XP changed");
                    } else if (entity instanceof Sheep sheep) {
                        type = "sheep";
                        require(dx == 0 && sheep.getColor() == DyeColor.CYAN, "sheep changed");
                    } else {
                        continue;
                    }
                    require(seen.put(type, entity.getUniqueId()) == null, "duplicate " + type);
                }
            }
            boolean hasSheep = (round % 2 == 0) == (x < 0);
            require(seen.size() == (hasSheep ? 4 : 3) && seen.containsKey("sheep") == hasSheep, "wrong destination");
            require(restart || seen.equals(expected), "identity mismatch " + seen);
            getLogger().info("WORLD_TRIAL round=" + round + " region=" + owner + " x=" + x + " ids=" + seen);
            if (ready.incrementAndGet() % 2 != 0) return;
            require(sites.getFirst().owner != sites.getLast().owner, "expected two separate regions");
            if (round == ROUNDS) {
                getLogger().info("WORLD_TRIAL_DONE transit PASS read=" + restart + " world=" + world.getUID());
                return;
            }
            Site from = sites.get(round % 2);
            Site to = sites.get(1 - round % 2);
            UUID id = from.expected.remove("sheep");
            to.expected.put("sheep", id);
            Bukkit.getRegionScheduler().execute(TransitTrial.this, world, from.x, Z, () -> {
                var sheep = world.getEntity(id);
                require(sheep instanceof Sheep && sheep.isValid(), "source missing");
                sheep.teleportAsync(to.at(11.5)).thenAccept(ok -> {
                    if (ok && TickRegionScheduler.getCurrentRegion().id == to.owner) {
                        unload(round);
                    } else {
                        getLogger().severe("sheep did not arrive in destination region");
                    }
                });
            });
        }
    }
}
