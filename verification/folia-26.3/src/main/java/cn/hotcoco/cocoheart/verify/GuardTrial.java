package cn.hotcoco.cocoheart.verify;

import java.lang.reflect.Proxy;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 两个实际登录角色与隔离的保护服务。测试不依赖正式领地或箱锁数据。 */
public final class GuardTrial extends JavaPlugin implements Listener {
    private final AtomicInteger here = new AtomicInteger();
    private World world;
    private UUID visitor;
    private boolean revoke;
    private boolean fault;
    private boolean noHopper;
    private boolean cancel;
    private int checks;
    private final BlockPos box = new BlockPos(48, -60, 9);

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_guard"), "isolated test");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void opening(InventoryOpenEvent event) {
        if (cancel) event.setCancelled(true);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        require(Set.of("CocoWest", "CocoEast").contains(player.getName()), "unknown client");
        player.getScheduler().runDelayed(this, tick -> player.teleportAsync(new Location(world, 48.5, -60, 7.5))
                .thenAccept(ok -> {
                    require(ok, "travel");
                    if (here.incrementAndGet() == 2) Bukkit.getRegionScheduler().runDelayed(this, world, 3, 0, run -> {
                        try {
                            test();
                        } catch (ReflectiveOperationException failure) {
                            throw new IllegalStateException(failure);
                        }
                    }, 20);
                }), null, 6);
    }

    private void install() throws ReflectiveOperationException {
        var api = Class.forName("cn.hotcoco.cocoheart.protection.ContainerAccess");
        var rule = Class.forName(api.getName() + "$Policy");
        var policy = Proxy.newProxyInstance(rule.getClassLoader(), new Class<?>[]{rule}, (proxy, method, args) -> {
            if (method.getName().equals("hashCode")) return System.identityHashCode(proxy);
            if (method.getName().equals("equals")) return proxy == args[0];
            if (method.getName().equals("toString")) return "GuardTrial";
            var request = args[0];
            var type = request.getClass();
            String action = type.getMethod("action").invoke(request).toString();
            int x = (int) type.getMethod("x").invoke(request);
            var who = type.getMethod("player").invoke(request);
            checks++;
            if (fault && x == 48) throw new IllegalStateException("isolated policy outage");
            if (who == null) return !(noHopper && action.equals("INSERT"));
            return !visitor.equals(who) || !revoke || x != 47;
        });
        api.getMethod("register", Plugin.class, rule).invoke(null, this, policy);
    }

    private void test() throws ReflectiveOperationException {
        var level = ((CraftWorld) world).getHandle();
        var owner = ((CraftPlayer) Bukkit.getPlayerExact("CocoWest")).getHandle();
        var guest = ((CraftPlayer) Bukkit.getPlayerExact("CocoEast")).getHandle();
        visitor = guest.getUUID();
        var state = Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.NORTH);
        var left = box.west();
        level.setBlock(left, state.setValue(ChestBlock.TYPE, ChestType.LEFT), 2);
        level.setBlock(box, state.setValue(ChestBlock.TYPE, ChestType.RIGHT), 2);
        var right = (Container) level.getBlockEntity(box);
        right.setItem(0, new ItemStack(Items.EMERALD, 13));
        install();
        require(open(level, owner) && open(level, guest), "open shared");
        require(guest.containerMenu.slots.getFirst().container.getContainerSize() == 54, "double chest");
        revoke = true;
        var guardedInventory = guest.containerMenu.slots.getFirst().container;
        guest.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, guest);
        require(right.getItem(0).getCount() == 13 && guest.getInventory().countItem(Items.EMERALD) == 0, "revoked click");
        require(guest.containerMenu == guest.inventoryMenu, "stale window stayed open");
        var api = Class.forName("cn.hotcoco.cocoheart.protection.ContainerAccess");
        var action = Class.forName(api.getName() + "$Action");
        var result = api.getMethod("check", Container.class, action, ServerPlayer.class)
                .invoke(null, guardedInventory, action.getField("CHANGE").get(null), guest);
        require(result.toString().equals("DENY"), "helper bypass");
        owner.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, owner);
        require(owner.getInventory().countItem(Items.EMERALD) == 13 && right.getItem(0).isEmpty(), "owner");
        owner.closeContainer();
        require(!open(level, guest), "locked half");
        cancel = true;
        require(!open(level, owner), "cancel overridden");
        cancel = false;
        fault = true;
        require(!open(level, owner), "failure opened");
        testHopper(level);
        fault = false;
        require(open(level, owner), "service did not recover");
        owner.closeContainer();
        Bukkit.getServicesManager().unregisterAll(this);
        require(!open(level, owner), "missing provider");
        install();
        require(open(level, owner) && checks > 5, "re-register");
        owner.closeContainer();
        getLogger().info("WORLD_TRIAL_DONE guard PASS players=2 owner=13 visitor=0 double=true revocation=true"
                + " helper=true hopper=true cancellation=true outage=true reRegister=true checks=" + checks);
    }

    private boolean open(ServerLevel level, ServerPlayer user) {
        return user.openMenu(level.getBlockState(box).getMenuProvider(level, box)).isPresent();
    }

    private void testHopper(ServerLevel level) {
        var pos = new BlockPos(50, 80, 8);
        level.setBlock(pos.below(), Blocks.BARREL.defaultBlockState(), 2);
        level.setBlock(pos, Blocks.HOPPER.defaultBlockState(), 2);
        var source = (HopperBlockEntity) level.getBlockEntity(pos);
        var target = (Container) level.getBlockEntity(pos.below());
        source.setItem(0, new ItemStack(Items.DIAMOND, 17));
        noHopper = true;
        source.setCooldown(0);
        HopperBlockEntity.pushItemsTick(level, pos, source.getBlockState(), source);
        require(source.getItem(0).getCount() == 17 && target.isEmpty(), "automation denied");
        noHopper = false;
        source.setCooldown(0);
        HopperBlockEntity.pushItemsTick(level, pos, source.getBlockState(), source);
        require(source.getItem(0).getCount() == 16 && target.getItem(0).getCount() == 1, "unrelated hopper");
    }

    private static void require(boolean ok, String what) {
        if (!ok) throw new IllegalStateException("container guard " + what);
    }
}
