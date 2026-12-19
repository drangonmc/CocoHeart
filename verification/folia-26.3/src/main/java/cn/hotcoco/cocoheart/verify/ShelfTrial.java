package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ShelfBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 让一个角色在区块边界操作三联置物架，每格数量不同，禁止只靠总数判定。 */
public final class ShelfTrial extends JavaPlugin implements Listener {
    private final String phase = System.getProperty("trial.phase");
    private final String[] cut = System.getProperty("trial.cut").split("-");
    private final BlockPos center = new BlockPos(1551, -60, 8);
    private final BlockPos single = center.above();
    private ServerPlayer actor;
    private boolean cancel;
    private int denyX, hits;

    @Override
    public void onEnable() {
        check(Bukkit.getIp().equals("127.0.0.1") && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_shelf"), "isolated fixture");
        Bukkit.getPluginManager().registerEvents(this, this);
        if (cut[0].equals("rules")) {
            BoxRule.registerActor(this, (action, vehicle, x, id) -> {
                if (actor == null || !actor.getUUID().equals(id)) return false;
                if (action.equals("CHANGE")) {
                    hits++;
                    getLogger().info("SHELF_CHANGE x=" + x + " deny=" + denyX);
                    if (x == denyX) return false;
                }
                return true;
            });
        }
        getLogger().info("TRADE_READY shelf");
    }

    @EventHandler
    public void interact(PlayerInteractEvent event) {
        if (cancel && event.getClickedBlock() != null) {
            event.setCancelled(true);
            cancel = false;
        }
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var player = event.getPlayer();
        check(player.getName().equals("CocoWest") && actor == null, "actor");
        actor = ((CraftPlayer) player).getHandle();
        player.setInvulnerable(true);
        player.getScheduler().runDelayed(this, task -> player.teleportAsync(
                new Location(player.getWorld(), 1551.5, -60, 6.5)).thenAccept(ok -> {
                    check(ok, "arrival");
                    player.getScheduler().runDelayed(this, job -> play(), null, 16);
                }), null, 4);
    }

    private Container rack(BlockPos pos) {
        return (Container) actor.level().getBlockEntity(pos);
    }

    private void use(BlockPos pos, InteractionHand hand) {
        var hit = new BlockHitResult(Vec3.atCenterOf(pos).add(0, 0, -.5), Direction.NORTH, pos, false);
        var level = actor.level();
        var state = level.getBlockState(pos);
        var block = (ShelfBlock)state.getBlock();
        var parts = block.getAllBlocksConnectedTo(level, pos);
        boolean same = level.getBlockEntity(pos).getBlockState() == state;
        var result = actor.gameMode.useItemOn(actor, level, actor.getItemInHand(hand), hand, hit);
        getLogger().info("SHELF_USED x=" + pos.getX() + " y=" + pos.getY() + " size=" + parts.size()
                + " state=" + state + " same=" + same + " result=" + result.getClass().getSimpleName()
                + " loaded=" + (level.getChunkIfLoaded(pos.east(2)) != null));
    }

    private List<BlockPos> order() {
        var result = ((ShelfBlock) Blocks.OAK_SHELF).getAllBlocksConnectedTo(actor.level(), center);
        check(result.size() == 3 && result.contains(center.west()) && result.contains(center.east()), "three shelves " + result);
        return result;
    }

    private void fill() {
        var order = order();
        for (int i = 0; i < 9; i++) {
            actor.getInventory().setItem(i, new ItemStack(Items.DIAMOND, i + 1));
            rack(order.get(i / 3)).setItem(i % 3, new ItemStack(Items.EMERALD, 20 + i));
        }
    }

    private String verify(boolean swapped) {
        var order = order();
        int bag = 0, shelf = 0;
        for (int i = 0; i < 9; i++) {
            var diamond = new ItemStack(Items.DIAMOND, i + 1);
            var emerald = new ItemStack(Items.EMERALD, 20 + i);
            if (ItemStack.matches(actor.getInventory().getItem(i), swapped ? emerald : diamond)) bag++;
            if (ItemStack.matches(rack(order.get(i / 3)).getItem(i % 3), swapped ? diamond : emerald)) shelf++;
        }
        return "bag=" + bag + ":shelf=" + shelf + ":slots=" + (bag + shelf);
    }

    private void play() {
        var level = actor.level();
        check(Bukkit.isOwnedByCurrentRegion(actor.getBukkitEntity()) && Bukkit.isOwnedByCurrentRegion(level.getWorld(), 96, 0)
                && Bukkit.isOwnedByCurrentRegion(level.getWorld(), 97, 0), "ownership");
        if (phase.equals("seed")) {
            for (int n = -1; n <= 1; n++) {
                var pos = center.offset(n, 0, 0);
                level.setBlock(pos.below(), Blocks.REDSTONE_BLOCK.defaultBlockState(), 3);
                level.setBlock(pos, Blocks.OAK_SHELF.defaultBlockState().setValue(ShelfBlock.POWERED, true), 3);
            }
            level.setBlock(single, Blocks.OAK_SHELF.defaultBlockState(), 3);
            actor.getInventory().setSelectedSlot(0);
            fill();
            cancel = true;
            use(center, InteractionHand.MAIN_HAND);
            check(!cancel && verify(false).endsWith("slots=18"), "cancelled");
            use(center, InteractionHand.OFF_HAND);
            check(verify(false).endsWith("slots=18"), "offhand");
            if (cut[0].equals("rules")) {
                for (int n : new int[] {1, 0, -1}) {
                    denyX = center.getX() + n;
                    hits = 0;
                    use(center, InteractionHand.MAIN_HAND);
                    if (!verify(false).endsWith("slots=18") || hits == 0) {
                        done("denied-changed=" + n + ":" + verify(false) + ":checks=" + hits);
                        return;
                    }
                }
                denyX = single.getX();
                use(single, InteractionHand.MAIN_HAND);
                check(rack(single).isEmpty() && verify(false).endsWith("slots=18"), "single denied");
            }
            denyX = 0;
            use(single, InteractionHand.MAIN_HAND);
            check(rack(single).getItem(1).is(Items.DIAMOND) && actor.getInventory().getItem(0).isEmpty(), "single insert");
            use(single, InteractionHand.MAIN_HAND);
            check(rack(single).isEmpty() && verify(false).endsWith("slots=18"), "single remove");
            hits = 0;
            use(center.east(), InteractionHand.MAIN_HAND);
            check(verify(true).endsWith("slots=18") && (!cut[0].equals("rules") || hits == 3),
                    "normal exchange " + verify(true) + " checks=" + hits);
            use(center.west(), InteractionHand.MAIN_HAND);
            check(verify(false).endsWith("slots=18"), "reverse exchange");
            done("seeded");
            return;
        }
        if (!phase.equals("write")) {
            done(verify(true));
            return;
        }
        check(verify(false).endsWith("slots=18"), "saved fixture");
        use(center, InteractionHand.MAIN_HAND);
        String result = verify(true);
        if (cut[1].equals("player")) {
            actor.getBukkitEntity().saveData();
            done(result);
        } else {
            int x = cut[1].equals("west") ? 96 : 97;
            level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(x, 0).save(false);
            Bukkit.getAsyncScheduler().runNow(this, job -> {
                MoonriseRegionFileIO.flush(level);
                done(result);
            });
        }
    }

    private void done(String value) {
        getLogger().info("TRADE_DONE " + phase + " " + value);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("shelf " + message);
    }
}
