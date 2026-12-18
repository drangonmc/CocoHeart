package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.plugin.java.JavaPlugin;

/** 两人分别站在区块线两侧。每次只存指定一方，不能顺便打开其他容器。 */
public final class PassageTrial extends JavaPlugin implements Listener {
    private final String phase = System.getProperty("trial.phase");
    private final String[] options = System.getProperty("trial.cut").split("-");
    private final AtomicInteger ready = new AtomicInteger();
    private final BlockPos left = new BlockPos(1551, -60, 8);
    private final BlockPos right = left.east();
    private volatile Player west, east;
    private boolean rejected, pickUp;

    @Override
    public void onEnable() {
        check(Bukkit.getIp().equals("127.0.0.1") && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_passage"), "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("TRADE_READY relay");
    }

    @EventHandler
    public void transfer(InventoryMoveItemEvent event) {
        if (!rejected && event.getItem().getType() == Material.EMERALD) {
            event.setCancelled(true);
            rejected = true;
        }
    }

    @EventHandler
    public void interact(PlayerInteractEvent event) {
        if (!rejected && event.getClickedBlock() != null && event.getClickedBlock().getType() == Material.CHISELED_BOOKSHELF) {
            event.setCancelled(true);
            rejected = true;
        }
    }

    @EventHandler
    public void collect(EntityPickupItemEvent event) {
        if (!pickUp) event.setCancelled(true);
    }

    @EventHandler
    public void joined(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        p.setInvulnerable(true);
        boolean sender = p.getName().equals("CocoWest");
        check(sender || p.getName().equals("CocoEast"), "actor");
        if (sender) west = p; else east = p;
        p.getScheduler().runDelayed(this, job -> p.teleportAsync(new Location(p.getWorld(), sender ? 1549.5 : 1553.5, -60, 6.5))
                .thenAccept(ok -> {
                    check(ok, "arrival");
                    p.getScheduler().runDelayed(this, task -> {
                        if (ready.incrementAndGet() == 2) play();
                    }, null, 16);
                }), null, 4);
    }

    private static ServerPlayer handle(Player p) {
        check(Bukkit.isOwnedByCurrentRegion(p), "owner");
        return ((CraftPlayer) p).getHandle();
    }

    private Container box(BlockPos pos) {
        return (Container) handle(west).level().getBlockEntity(pos);
    }

    private static int count(Player p, Material type) {
        return p.getInventory().all(type).values().stream().mapToInt(ItemStack::getAmount).sum();
    }

    private static int count(Container c) {
        int n = 0;
        for (int i = 0; i < c.getContainerSize(); ++i) n += c.getItem(i).getCount();
        return n;
    }

    private static ItemStack book() {
        ItemStack stack = new ItemStack(Material.WRITABLE_BOOK);
        stack.editMeta(BookMeta.class, meta -> meta.setPages("sealed parcel"));
        return stack;
    }

    private void play() {
        var level = handle(west).level();
        check(handle(east).level() == level && Bukkit.isOwnedByCurrentRegion(west.getWorld(), 96, 0)
                && Bukkit.isOwnedByCurrentRegion(west.getWorld(), 97, 0), "two adjacent chunks");
        boolean chain = options[0].equals("chain");
        if (phase.equals("seed")) {
            for (int i = 0; i < 36; i++) east.getInventory().setItem(i, new ItemStack(Material.DIRT, 64));
            if (chain) {
                level.setBlock(left, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.EAST), 3);
                level.setBlock(left.above(), Blocks.BARREL.defaultBlockState(), 3);
                level.setBlock(right, Blocks.BARREL.defaultBlockState(), 3);
                west.getInventory().setItem(4, new ItemStack(Material.EMERALD, 7));
                east.getInventory().setItem(8, new ItemStack(Material.EMERALD, 61));
            } else {
                level.setBlock(left, Blocks.CHISELED_BOOKSHELF.defaultBlockState(), 3);
                level.setBlock(right, Blocks.JUKEBOX.defaultBlockState(), 3);
                west.getInventory().setItemInOffHand(book());
                east.getInventory().setItemInOffHand(new ItemStack(Material.MUSIC_DISC_13));
            }
            done("seeded");
            return;
        }
        if (phase.equals("write") && chain) {
            click(handle(west), left.above(), true);
            west.getScheduler().runDelayed(this, job -> {
                check(rejected && count(box(right)) == 7 && count(box(left.above())) == 0 && count(box(left)) == 0, "transfer");
                click(handle(east), right, false);
                inspect();
            }, null, 105);
        } else {
            if (phase.equals("write")) direct();
            inspect();
        }
    }

    private void click(ServerPlayer user, BlockPos pos, boolean deposit) {
        check(user.openMenu((MenuProvider) box(pos)).isPresent(), "menu");
        var menu = user.containerMenu;
        if (deposit) {
            var source = menu.slots.stream().filter(s -> s.getItem().is(Items.EMERALD)).findFirst().orElseThrow();
            menu.clicked(source.index, 0, ContainerInput.QUICK_MOVE, user);
        } else {
            menu.clicked(0, 0, ContainerInput.QUICK_MOVE, user);
            check(count(box(right)) == 4 && count(east, Material.EMERALD) == 64, "partial stack");
            menu.clicked(0, 1, ContainerInput.SWAP, user);
        }
        user.closeContainer();
    }

    private static void use(ServerPlayer player, BlockPos pos, InteractionHand hand) {
        var hit = new BlockHitResult(Vec3.atCenterOf(pos).add(0, .22, -.5), Direction.NORTH, pos, false);
        player.gameMode.useItemOn(player, player.level(), player.getItemInHand(hand), hand, hit);
    }

    private List<Item> loose() {
        return west.getNearbyEntities(12, 7, 12).stream().filter(Item.class::isInstance).map(Item.class::cast).toList();
    }

    private void direct() {
        use(handle(west), left, InteractionHand.OFF_HAND);
        check(rejected && count(box(left)) == 0 && west.getInventory().getItemInOffHand().equals(book()), "cancel");
        use(handle(west), left, InteractionHand.OFF_HAND);
        use(handle(east), right, InteractionHand.OFF_HAND);
        check(count(box(left)) == 1 && count(box(right)) == 1, "offhand");
        use(handle(east), left, InteractionHand.MAIN_HAND);
        use(handle(east), right, InteractionHand.MAIN_HAND);
        check(loose().size() == 2, "full bag and ejection");
        if (options[0].equals("collect")) {
            pickUp = true;
            for (Item item : loose()) {
                item.setPickupDelay(0);
                ((ItemEntity) ((CraftEntity) item).getHandle()).playerTouch(handle(west));
            }
        }
    }

    private void inspect() {
        String state;
        if (options[0].equals("chain")) {
            check(count(box(left)) == 0 && count(box(left.above())) == 0 && count(west, Material.EMERALD) == 0, "old position");
            check(east.getInventory().getItem(8).equals(new ItemStack(Material.EMERALD, 64))
                    && east.getInventory().getItem(1).equals(new ItemStack(Material.EMERALD, 4))
                    && count(east, Material.EMERALD) == 68 && count(east, Material.DIRT) == 34 * 64, "new position");
            check(count(box(right)) == 64 && box(right).getItem(0).is(Items.DIRT) && loose().isEmpty(), "counterpart");
            state = "east=64+4 barrelDirt=64";
        } else {
            check(count(box(left)) == 0 && count(box(right)) == 0 && count(east, Material.DIRT) == 36 * 64, "containers");
            check(west.getInventory().getItemInOffHand().isEmpty() && east.getInventory().getItemInOffHand().isEmpty(), "hands");
            boolean held = options[0].equals("collect");
            var items = held ? Arrays.stream(west.getInventory().getStorageContents()).filter(s -> s != null && !s.isEmpty()).toList()
                    : loose().stream().map(Item::getItemStack).toList();
            check(items.size() == 2 && items.contains(book()) && items.contains(new ItemStack(Material.MUSIC_DISC_13)), "contents");
            check(held ? loose().isEmpty() : west.getInventory().isEmpty(), "no duplicate");
            state = held ? "west=book+disc" : "ground=book+disc";
        }
        if (!phase.equals("write")) { done(state); return; }
        switch (options[1]) {
            case "west", "east" -> {
                (options[1].equals("west") ? west : east).saveData();
                done(state);
            }
            case "left", "right" -> {
                var level = handle(west).level();
                level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(
                        options[1].equals("left") ? 96 : 97, 0).save(false);
                Bukkit.getAsyncScheduler().runNow(this, job -> { MoonriseRegionFileIO.flush(level); done(state); });
            }
            default -> throw new IllegalArgumentException("side");
        }
    }

    private void done(String result) {
        getLogger().info("TRADE_DONE " + phase + " " + result);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("relay " + message);
    }
}
