package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 两个不同的试验插件在两个地区同时等待并抛错。只在本机临时服运行。 */
public final class OutageTrial extends JavaPlugin implements Listener {
    private enum Site {
        WEST("CocoWest", -2048, Items.EMERALD, 13),
        EAST("CocoEast", 2048, Items.DIAMOND, 17),
        OTHER("CocoOther", 0, Items.QUARTZ, 9);

        final String player;
        final int x;
        final Item item;
        final int count;

        Site(String player, int x, Item item, int count) {
            this.player = player;
            this.x = x;
            this.item = item;
            this.count = count;
        }

        static Site find(String name) {
            for (Site site : values()) if (site.player.equals(name)) return site;
            throw new IllegalStateException("unknown role");
        }
    }

    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final CountDownLatch entered = new CountDownLatch(2);
    private final AtomicInteger waiting = new AtomicInteger();
    private final AtomicInteger failures = new AtomicInteger();
    private final AtomicInteger done = new AtomicInteger();
    private final Object shared = new Object();
    private volatile boolean locked;
    private volatile boolean waitedForLock;
    private volatile int during;
    private boolean messages;
    private volatile int receivedSlot = -1;
    private String phase;
    private World world;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        phase = System.getProperty("cocoheart.regionTrial", "");
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_outage")
                && Set.of("outage-free", "outage-full", "outage-shared", "outage-read").contains(phase), "isolation");
        messages = java.nio.file.Files.exists(java.nio.file.Path.of("messages.trial"));
        var lock = (BoxRule) Bukkit.getPluginManager().getPlugin("CocoHeartBoxRule");
        require(lock != null && lock.isEnabled(), "test lock");
        BoxRule.registerPosition(lock, (action, vehicle, x) -> {
            if (action.equals("CHANGE") && x == Site.EAST.x) fail(false);
            return true;
        });
        BoxRule.registerPosition(this, (action, vehicle, x) -> {
            if (action.equals("CHANGE") && x == Site.WEST.x) fail(true);
            if (x == Site.OTHER.x && phase.equals("outage-shared") && locked) {
                // 模拟同一插件在两地都要访问一份排他资源。
                synchronized (shared) {
                    waitedForLock = !locked;
                }
            }
            return true;
        });
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void fail(boolean west) {
        waiting.incrementAndGet();
        entered.countDown();
        try {
            require(entered.await(3, TimeUnit.SECONDS), "no overlap");
            if (west && phase.equals("outage-shared")) {
                synchronized (shared) {
                    locked = true;
                    try {
                        Thread.sleep(450);
                    } finally {
                        locked = false;
                    }
                }
            } else {
                Thread.sleep(450);
            }
            failures.incrementAndGet();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        } finally {
            waiting.decrementAndGet();
        }
        getLogger().info("OUTAGE_FAULT " + (west ? "west" : "east"));
        throw new IllegalStateException("isolated outage " + (west ? "west" : "east"));
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        // Paper 格式插件可能在本试验插件之后才启用。等到玩家登录再核对。
        if (messages) {
            for (String name : Set.of("ClassicRules", "ClassicPing", "ClassicLevel", "PaperWelcome")) {
                require(Bukkit.getPluginManager().isPluginEnabled(name), "legacy consumer missing " + name);
            }
        }
        var actor = event.getPlayer();
        var site = Site.find(actor.getName());
        actor.getScheduler().runDelayed(this, t -> actor.teleportAsync(new Location(world, site.x + .5, -60, 1542.5))
                .thenAccept(ok -> {
                    require(ok, "travel");
                    actor.getScheduler().runDelayed(this, task -> {
                        var user = ((CraftPlayer) actor).getHandle();
                        var pos = new BlockPos(site.x, -60, 1544);
                        if (!reading()) user.level().setBlock(pos, Blocks.BARREL.defaultBlockState(), 2);
                        var barrel = (Container) user.level().getBlockEntity(pos);
                        require(barrel != null, "no barrel");
                        if (!reading()) barrel.setItem(0, new ItemStack(site.item, site.count));
                        require(regions.add(TickRegionScheduler.getCurrentRegion().id), "merged regions");
                        start(site, user, barrel);
                    }, null, 15);
                }), null, 7);
    }

    private void start(Site site, ServerPlayer user, Container barrel) {
        user.getBukkitEntity().getScheduler().runAtFixedRate(this, task -> {
            if (regions.size() != 3) return;
            require(Bukkit.isOwnedByCurrentRegion(user.getBukkitEntity()), "foreign player");
            if (!reading()) {
                if (site != Site.OTHER) {
                    require(user.openMenu((MenuProvider) barrel).isPresent(), "open");
                    user.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, user);
                    require(user.containerMenu == user.inventoryMenu, "fault left window open");
                } else if (failures.get() != 2) {
                    if (waiting.get() == 2 && (!phase.equals("outage-shared") || locked)) {
                        require(user.openMenu((MenuProvider) barrel).isPresent(), "third open");
                        user.closeContainer();
                        if (messages && during == 0 && phase.equals("outage-free")) {
                            require(user.getBukkitEntity().performCommand("classiclevel"), "query during faults");
                        }
                        if (waiting.get() == 2) during++;
                    }
                    return;
                } else {
                    require(user.openMenu((MenuProvider) barrel).isPresent(), "after delay");
                    user.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, user);
                    user.closeContainer();
                }
            }
            task.cancel();
            inspect(site, user, barrel);
        }, null, 1, 1);
    }

    private boolean reading() {
        return phase.equals("outage-read");
    }

    private void inspect(Site site, ServerPlayer user, Container barrel) {
        var bag = user.getInventory();
        boolean received = site == Site.OTHER;
        for (Site parcel : Site.values()) {
            require(bag.countItem(parcel.item) == (received && parcel == site ? parcel.count : 0), "wrong recipient");
            require(barrel.countItem(parcel.item) == (!received && parcel == site ? parcel.count : 0), "wrong barrel");
        }
        if (received) {
            require(barrel.isEmpty(), "not emptied");
            for (int i = 0; i < bag.getContainerSize(); i++) {
                if (bag.getItem(i).is(site.item) && bag.getItem(i).getCount() == site.count) receivedSlot = i;
            }
        } else {
            require(barrel.getItem(0).getCount() == site.count, "changed slot");
        }
        if (messages) {
            var actor = user.getBukkitEntity();
            require(actor.performCommand("classicping"), "ping after faults");
            var permission = actor.addAttachment(this, "classic.rules", received);
            require(permission != null && actor.performCommand("classicrules"), "rules after faults");
            actor.removeAttachment(permission);
        }
        if (!reading()) user.getBukkitEntity().saveData();
        if (done.incrementAndGet() != 3) return;
        require(receivedSlot >= 0 && (reading() || failures.get() == 2), "missing receipt");
        if (phase.equals("outage-free")) require(during >= 2, "spare thread stalled");
        if (phase.equals("outage-full")) require(during == 0, "unexpected worker count");
        if (phase.equals("outage-shared")) require(waitedForLock, "shared lock not exercised");
        getLogger().info("OUTAGE_DONE " + phase + " regions=3 faults=" + failures.get() + " during=" + during
                + " sharedWait=" + waitedForLock + " west=13 east=17 other=9 slot=" + receivedSlot);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("outage " + message);
    }
}
