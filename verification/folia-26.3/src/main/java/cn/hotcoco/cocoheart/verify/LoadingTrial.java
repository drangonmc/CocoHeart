package cn.hotcoco.cocoheart.verify;

import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 只测传送门使用的加载时限和续期，直接添加游戏的原生加载请求。 */
public final class LoadingTrial extends JavaPlugin {
    private static final BlockPos POS = new BlockPos(392, 75, 1544);
    private World world;
    private ServerLevel level;
    private volatile boolean verified;

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !"cocoheart_trial_loading".equals(world.getName())) {
            throw new IllegalStateException("not a local trial");
        }
        level = ((CraftWorld) world).getHandle();
        Bukkit.getGlobalRegionScheduler().runDelayed(this, start -> {
            world.setChunkForceLoaded(24, 96, true);
            Bukkit.getRegionScheduler().runDelayed(this, world, 24, 96, ignored -> prepare(), 15);
        }, 3);
    }

    private void renew() {
        level.getChunkSource().addTicketWithRadius(TicketType.PORTAL, ChunkPos.containing(POS), 3);
    }

    private void prepare() {
        level.setBlockAndUpdate(POS.below(), Blocks.BARREL.defaultBlockState());
        level.setBlockAndUpdate(POS, Blocks.HOPPER.defaultBlockState());
        ((Container) level.getBlockEntity(POS)).setItem(0, new ItemStack(Items.DIAMOND, 64));
        renew();
        Bukkit.getRegionScheduler().runDelayed(this, world, 24, 96, ignored -> renew(), 160);
        Bukkit.getRegionScheduler().runDelayed(this, world, 24, 96, ignored -> {
            int delivered = ((Container) level.getBlockEntity(POS.below())).getItem(0).getCount();
            int left = ((Container) level.getBlockEntity(POS)).getItem(0).getCount();
            if (delivered < 40 || delivered + left != 64) {
                throw new IllegalStateException("unexpected transfer count");
            }
            getLogger().info("WORLD_TRIAL tick=355 delivered=" + delivered + " left=" + left);
            verified = true;
        }, 355);
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            world.setChunkForceLoaded(24, 96, false);
            if (world.isChunkForceLoaded(24, 96)) throw new IllegalStateException("forced chunk not released");
            var holders = level.moonrise$getChunkTaskScheduler().chunkHolderManager;
            var count = new AtomicInteger();
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
                int ticks = count.incrementAndGet() * 5;
                if (ticks > 850) throw new IllegalStateException("chunk stayed loaded");
                if (holders.getChunkHolder(24, 96) == null) {
                    task.cancel();
                    getLogger().info("WORLD_TRIAL_DONE loading " + (verified ? "PASS" : "FAIL") + " released=" + ticks);
                }
            }, 5, 5);
        });
    }
}
