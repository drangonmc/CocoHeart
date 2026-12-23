package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.protection.ContainerAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShelfBlock;
import net.minecraft.world.level.block.entity.ShelfBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 只在测试世界核对架子已改变、插件明确拒绝和失去服务三种消息。 */
public final class NoticeTrial extends JavaPlugin implements Listener {
    private Runnable replace;
    private int replacements;
    private final String scenario = System.getProperty("trial.cut");

    @Override public void onEnable() {
        require(Bukkit.hasWhitelist() && !Bukkit.getOnlineMode() && "127.0.0.1".equals(Bukkit.getIp())
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_notice"));
        if ("replaced".equals(scenario)) {
            ContainerAccess.register(this, request -> {
                require(request.action() == ContainerAccess.Action.OPEN);
                replace.run();
                return true;
            });
        }
        if ("deny".equals(scenario)) ContainerAccess.register(this, request -> false);
        if ("unavailable".equals(scenario)) {
            ContainerAccess.register(this, request -> true);
            Bukkit.getServicesManager().unregisterAll(this);
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY notice");
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var actor = event.getPlayer();
        require(!actor.isOp() && actor.getName().equals("CocoTrial"));
        actor.getScheduler().runDelayed(this, task -> {
            var player = ((CraftPlayer) actor).getHandle();
            var level = player.level();
            var pos = player.blockPosition().east();
            var old = Blocks.OAK_SHELF.defaultBlockState();
            level.setBlock(pos, old, 3);
            var shelf = (ShelfBlockEntity) level.getBlockEntity(pos);
            shelf.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
            boolean stale = "stale".equals(scenario);
            if (stale) level.setBlock(pos, old.cycle(ShelfBlock.FACING), 2);
            require(level.getBlockEntity(pos) == shelf && (level.getBlockState(pos) == old) != stale);
            replace = () -> {
                var replacement = new ShelfBlockEntity(pos, old);
                replacement.setItem(0, shelf.removeItemNoUpdate(0));
                level.removeBlockEntity(pos);
                level.setBlockEntity(replacement);
                replacements++;
            };
            require(ContainerAccess.shelves(player, level, pos, old, shelf).isEmpty());
            require(replacements == ("replaced".equals(scenario) ? 1 : 0));
            actor.getScheduler().runDelayed(this, later -> {
                var current = (ShelfBlockEntity) level.getBlockEntity(pos);
                require((shelf != current) == (replacements == 1));
                require(player.getInventory().isEmpty() && current.getItem(0).is(Items.IRON_INGOT)
                        && current.getItem(0).getCount() == 5);
                for (int i = 1; i < current.getContainerSize(); i++) require(current.getItem(i).isEmpty());
                getLogger().info("TRADE_DONE live notice " + scenario + " shelf=5 bag=0");
            }, null, 10);
        }, null, 12);
    }

    private static void require(boolean value) {
        if (!value) throw new IllegalStateException("shelf fixture");
    }
}
