package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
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
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.plugin.java.JavaPlugin;

/** 每个场景只走一种交接，避免后续菜单操作替先前动作补上玩家快照。 */
public final class CustodyTrial extends JavaPlugin implements Listener {
    private final String phase = System.getProperty("trial.phase");
    private final String action = System.getProperty("trial.action");
    private final BlockPos desk = new BlockPos(1540, -60, 9);
    private final BlockPos top = new BlockPos(1542, -58, 9);

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp()) && "cocoheart_trial_custody".equals(Bukkit.getWorlds().getFirst().getName()));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        require(p.getName().equals("CocoTrial"));
        p.setInvulnerable(true);
        if (phase.equals("seed")) {
            p.getScheduler().runDelayed(this, t -> p.teleportAsync(new Location(p.getWorld(), 1541.5, -60, 7.5))
                    .thenAccept(ok -> { require(ok); start(p); }), null, 5);
        } else start(p);
    }

    private void start(Player p) {
        p.getScheduler().runDelayed(this, t -> {
            require(Bukkit.isOwnedByCurrentRegion(p) && p.getLocation().getBlockX() == 1541);
            ServerPlayer user = ((CraftPlayer) p).getHandle();
            if (phase.equals("seed")) seed(user, p);
            if (!phase.equals("cut")) { inspect(p, user); return; }
            switch (action) {
                case "chain" -> {
                    move(user, top, true);
                    p.getScheduler().runDelayed(this, job -> {
                        require(count(user, top) == 0 && count(user, top.below()) == 0 && count(user, top.below(2)) == 7);
                        move(user, top.below(2), false);
                        require(bag(p, Material.EMERALD) == 7);
                        inspect(p, user);
                    }, null, 100);
                    return;
                }
                case "touch" -> {
                    for (int i = 0; i < 3; ++i) {
                        BlockPos pos = desk.east(i);
                        p.getInventory().setHeldItemSlot(i);
                        var hit = new BlockHitResult(Vec3.atCenterOf(pos).add(0, .22, -.5), Direction.NORTH, pos, false);
                        require(user.gameMode.useItemOn(user, user.level(), user.getMainHandItem(),
                                InteractionHand.MAIN_HAND, hit).consumesAction());
                        require(count(user, pos) == 1 && user.getMainHandItem().isEmpty());
                    }
                }
                case "desk" -> {
                    require(p.breakBlock(p.getWorld().getBlockAt(desk.getX(), desk.getY(), desk.getZ())));
                    for (var nearby : p.getNearbyEntities(6, 5, 6)) {
                        if (nearby instanceof Item drop) {
                            drop.setPickupDelay(0);
                            ((net.minecraft.world.entity.item.ItemEntity) ((CraftEntity) drop).getHandle()).playerTouch(user);
                        }
                    }
                    require(bag(p, Material.LECTERN) == 1 && bag(p, Material.WRITABLE_BOOK) == 1);
                }
                default -> throw new AssertionError(action);
            }
            inspect(p, user);
        }, null, 12);
    }

    private void seed(ServerPlayer player, Player p) {
        var level = player.level();
        var inventory = p.getInventory();
        switch (action) {
            case "chain" -> {
                level.setBlock(top, Blocks.BARREL.defaultBlockState(), 3);
                for (int i = 1; i <= 2; ++i) level.setBlock(top.below(i), Blocks.HOPPER.defaultBlockState(), 3);
                inventory.setItem(4, new ItemStack(Material.EMERALD, 7));
            }
            case "touch" -> {
                level.setBlock(desk, Blocks.DECORATED_POT.defaultBlockState(), 3);
                level.setBlock(desk.east(), Blocks.CHISELED_BOOKSHELF.defaultBlockState(), 3);
                level.setBlock(desk.east(2), Blocks.JUKEBOX.defaultBlockState(), 3);
                inventory.setItem(0, new ItemStack(Material.DIAMOND));
                inventory.setItem(1, new ItemStack(Material.BOOK));
                inventory.setItem(2, new ItemStack(Material.MUSIC_DISC_13));
            }
            case "desk" -> {
                level.setBlock(desk, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.HAS_BOOK, true), 2);
                var book = new ItemStack(Material.WRITABLE_BOOK);
                book.editMeta(BookMeta.class, pages -> pages.setPages("cocoheart-page"));
                var state = p.getWorld().getBlockAt(desk.getX(), desk.getY(), desk.getZ()).getState();
                ((org.bukkit.inventory.InventoryHolder) state).getInventory().setItem(0, book);
                inventory.setItemInMainHand(new ItemStack(Material.DIAMOND_AXE));
            }
            default -> throw new AssertionError(action);
        }
    }

    private static void move(ServerPlayer player, BlockPos pos, boolean deposit) {
        require(player.openMenu((MenuProvider) player.level().getBlockEntity(pos)).isPresent());
        var menu = player.containerMenu;
        int index = 0;
        if (deposit) {
            var slot = menu.slots.stream().filter(s -> s.getItem().is(Items.EMERALD)).findFirst().orElseThrow();
            index = slot.index;
        }
        menu.clicked(index, 0, ContainerInput.QUICK_MOVE, player);
        player.closeContainer();
    }

    private static int count(ServerPlayer user, BlockPos pos) {
        if (!(user.level().getBlockEntity(pos) instanceof Container box)) return 0;
        int amount = 0;
        for (int slot = 0; slot < box.getContainerSize(); ++slot) amount += box.getItem(slot).getCount();
        return amount;
    }

    private static int bag(Player p, Material material) {
        return p.getInventory().all(material).values().stream().mapToInt(ItemStack::getAmount).sum();
    }

    private void inspect(Player p, ServerPlayer user) {
        var level = user.level();
        String summary = switch (action) {
            case "chain" -> bag(p, Material.EMERALD) + "/" + p.getInventory().first(Material.EMERALD) + "/"
                    + count(user, top) + "/" + count(user, top.below()) + "/" + count(user, top.below(2));
            case "touch" -> bag(p, Material.DIAMOND) + "/" + count(user, desk)
                    + " " + bag(p, Material.BOOK) + "/" + count(user, desk.east())
                    + " " + bag(p, Material.MUSIC_DISC_13) + "/" + count(user, desk.east(2));
            case "desk" -> {
                var books = p.getInventory().all(Material.WRITABLE_BOOK);
                for (var book : books.values()) require(((BookMeta) book.getItemMeta()).getPage(1).equals("cocoheart-page"));
                yield bag(p, Material.LECTERN) + "/" + books.size() + "/"
                        + (level.getBlockEntity(desk) instanceof LecternBlockEntity ? 1 : 0);
            }
            default -> throw new AssertionError(action);
        };
        require(p.getNearbyEntities(6, 6, 6).stream().noneMatch(Item.class::isInstance));
        getLogger().info("BOUNDARY_ITEMS " + summary);
        if (!phase.equals("cut")) getLogger().info("BOUNDARY_DONE");
        else if ("target".equals(System.getProperty("trial.save"))) {
            p.saveData();
            getLogger().info("BOUNDARY_CUT");
        } else {
            level.moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(96, 0).save(false);
            Bukkit.getAsyncScheduler().runNow(this, ignored -> {
                MoonriseRegionFileIO.flush(level);
                getLogger().info("BOUNDARY_CUT");
            });
        }
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("unexpected custody result");
    }
}
