package cn.hotcoco.cocoheart.verify;

import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.java.JavaPlugin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

/** 只在独立试验世界运行。只有中断阶段会另外使用临时编译的写入拒绝点。 */
public final class RefusalTrial extends JavaPlugin implements Listener {
    private static final BlockPos BOX = new BlockPos(1540, -60, 11);
    private static final String RULE = "cocohearttrial.storage";
    private final String phase = System.getProperty("trial.phase");

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && "cocoheart_trial_refusal".equals(Bukkit.getWorlds().getFirst().getName()));
        var plugins = Bukkit.getPluginManager();
        var old = new Permission(RULE, PermissionDefault.TRUE);
        plugins.addPermission(old);
        plugins.removePermission(old);
        var fresh = new Permission(RULE, PermissionDefault.FALSE);
        plugins.addPermission(fresh);
        plugins.removePermission(old);
        require(plugins.getPermission(RULE) == fresh && !plugins.getDefaultPermissions(false).contains(old)
                && !plugins.getDefaultPermissions(true).contains(old));
        plugins.registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent join) {
        var p = join.getPlayer();
        require(p.getName().equals("CocoTrial") && !p.isOp());
        p.setInvulnerable(true);
        p.getScheduler().runDelayed(this, task -> atHome(p, false), null, 5);
    }

    private void atHome(Player p, boolean returning) {
        p.teleportAsync(new Location(p.getWorld(), 1541.5, -60, 9.5)).thenAccept(ok -> {
            require(ok);
            p.getScheduler().runDelayed(this, task -> check(p, returning), null, 15);
        });
    }

    private void check(Player p, boolean returning) {
        require(Bukkit.isOwnedByCurrentRegion(p) && !p.hasPermission(RULE));
        var grant = p.addAttachment(this, RULE, true);
        require(p.hasPermission(RULE));
        p.removeAttachment(grant);
        require(!p.hasPermission(RULE));
        var user = ((CraftPlayer) p).getHandle();
        var level = user.level();
        boolean seed = phase.equals("seed");
        if (seed) {
            level.setBlock(BOX, Blocks.BARREL.defaultBlockState(), 3);
            ((Container) level.getBlockEntity(BOX)).setItem(0, new net.minecraft.world.item.ItemStack(Items.GOLD_INGOT, 5));
        }
        var barrel = (Container) level.getBlockEntity(BOX);
        if (phase.equals("cut") && !returning) {
            require(user.openMenu((MenuProvider) barrel).isPresent());
            user.containerMenu.clicked(0, 0, ContainerInput.QUICK_MOVE, user);
            user.closeContainer();
            require(barrel.isEmpty() && p.getInventory().first(Material.GOLD_INGOT) == 8);
            p.teleportAsync(new Location(p.getWorld(), 2241.5, -60, 9.5)).thenAccept(ok -> {
                require(ok);
                waitForRefusal(p);
            });
            return;
        }
        if (returning) level.setBlock(BOX.above(), Blocks.STONE.defaultBlockState(), 3);
        int held = p.getInventory().all(Material.GOLD_INGOT).values().stream().mapToInt(stack -> stack.getAmount()).sum();
        int left = barrel.getItem(0).getCount();
        boolean marker = level.getBlockState(BOX.above()).is(Blocks.STONE);
        getLogger().info("REFUSAL_CHECK " + phase + " held=" + held + " left=" + left + " stone=" + marker);
        require(seed ? left == 5 && held == 0 : left == 0 && held == 5 && marker && p.getInventory().first(Material.GOLD_INGOT) == 8);
        getLogger().info("BOUNDARY_DONE");
    }

    private void waitForRefusal(Player p) {
        var attempts = new AtomicInteger();
        p.getScheduler().runAtFixedRate(this, task -> {
            require(attempts.incrementAndGet() < 200);
            if (!Files.exists(Path.of("refused.once"))) return;
            task.cancel();
            p.getScheduler().runDelayed(this, next -> {
                p.saveData();
                atHome(p, true);
            }, null, 25);
        }, null, 4, 5);
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalStateException("refusal fixture");
    }
}
