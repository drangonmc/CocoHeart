package cn.hotcoco.cocoheart.verify;

import com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent;
import io.papermc.paper.event.player.PlayerInsertLecternBookEvent;
import io.papermc.paper.event.player.PlayerLecternPageChangeEvent;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerSlotStateChangedPacket;
import net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.Filterable;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.WritableBookContent;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.CrafterBlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 只允许看时，切格、取书和配方填料都不应改变实际内容。使用游戏自己的菜单处理过程。 */
public final class SpecialTrial extends JavaPlugin implements Listener {
    private enum Mode { ALLOW, VIEW_ONLY, REVOKE, CANCEL, REOPEN }
    private Mode mode = Mode.ALLOW;
    private ServerPlayer player;
    private BoxRule lock;
    private MenuProvider alternative;
    private int callbacks;
    private final List<String> errors = new ArrayList<>();

    @Override
    public void onEnable() {
        require("127.0.0.1".equals(Bukkit.getIp())
                && Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_special"), "isolation");
        lock = (BoxRule) Bukkit.getPluginManager().getPlugin("CocoHeartBoxRule");
        require(lock != null && lock.isEnabled(), "test lock");
        lock.install();
        BoxRule.register(this, (action, vehicle) -> mode != Mode.VIEW_ONLY || !action.equals("CHANGE"));
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var user = event.getPlayer();
        require(user.getName().equals("CocoTrial"), "actor");
        user.getScheduler().runDelayed(this, tick -> user.teleportAsync(new Location(user.getWorld(), 48.5, -60, 7.5))
                .thenAccept(ok -> {
                    require(ok, "travel");
                    user.getScheduler().runDelayed(this, task -> {
                        player = ((CraftPlayer) user).getHandle();
                        check(player.level());
                    }, null, 16);
                }), null, 6);
    }

    @EventHandler
    public void insert(PlayerInsertLecternBookEvent event) {
        if (mode == Mode.CANCEL) event.setCancelled(true);
        revoke();
    }

    @EventHandler
    public void page(PlayerLecternPageChangeEvent event) {
        if (mode == Mode.CANCEL) event.setCancelled(true);
        revoke();
    }

    @EventHandler
    public void book(PlayerTakeLecternBookEvent event) {
        if (mode == Mode.CANCEL) event.setCancelled(true);
        revoke();
    }

    @EventHandler
    public void recipe(PlayerRecipeBookClickEvent event) {
        if (mode == Mode.CANCEL) event.setCancelled(true);
        revoke();
    }

    private void revoke() {
        callbacks++;
        if (mode == Mode.REVOKE) mode = Mode.VIEW_ONLY;
        if (mode == Mode.REOPEN) require(player.openMenu(alternative).isPresent(), "replacement window");
    }

    private void check(ServerLevel level) {
        var start = new BlockPos(48, -60, 9);
        level.setBlock(start.east(2), Blocks.FURNACE.defaultBlockState(), 2);
        alternative = (MenuProvider) level.getBlockEntity(start.east(2));
        insertBooks(level, start.north());
        crafter(level, start);
        lectern(level, start.east());
        furnace(level, start.west());
        getLogger().info("WORLD_TRIAL_DONE special " + (errors.isEmpty() ? "PASS" : "FAIL")
                + " callbacks=" + callbacks + " errors=" + errors);
    }

    private void insertBooks(ServerLevel level, BlockPos pos) {
        level.setBlock(pos, Blocks.LECTERN.defaultBlockState(), 2);
        var desk = (LecternBlockEntity) level.getBlockEntity(pos);
        for (Mode step : List.of(Mode.ALLOW, Mode.VIEW_ONLY, Mode.REVOKE, Mode.CANCEL)) {
            mode = step;
            desk.bookAccess.setItem(0, ItemStack.EMPTY);
            player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, new ItemStack(Items.WRITABLE_BOOK));
            LecternBlock.tryPlaceBook(player, level, pos, level.getBlockState(pos), player.getMainHandItem());
            int held = player.getMainHandItem().getCount();
            record("insert", step, "held=" + held + " desk=" + desk.getBook().getCount(),
                    desk.hasBook() == (step == Mode.ALLOW) && held + desk.getBook().getCount() == 1);
            player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, ItemStack.EMPTY);
        }
        mode = Mode.ALLOW;
    }

    private void crafter(ServerLevel level, BlockPos pos) {
        level.setBlock(pos, Blocks.CRAFTER.defaultBlockState(), 2);
        var machine = (CrafterBlockEntity) level.getBlockEntity(pos);
        for (Mode step : List.of(Mode.VIEW_ONLY, Mode.ALLOW)) {
            machine.setSlotState(3, true);
            open(machine, step);
            player.connection.handleContainerSlotStateChanged(
                    new ServerboundContainerSlotStateChangedPacket(3, player.containerMenu.containerId, false));
            boolean disabled = machine.isSlotDisabled(3);
            record("crafter", step, "disabled=" + disabled, disabled == (step == Mode.ALLOW));
            player.closeContainer();
        }
    }

    private void lectern(ServerLevel level, BlockPos pos) {
        level.setBlock(pos, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.HAS_BOOK, true), 2);
        var desk = (LecternBlockEntity) level.getBlockEntity(pos);
        var book = new ItemStack(Items.WRITABLE_BOOK);
        book.set(DataComponents.WRITABLE_BOOK_CONTENT, new WritableBookContent(List.of(
                Filterable.passThrough("first"), Filterable.passThrough("second"))));
        desk.setBook(book.copy());
        lock.denied = true;
        boolean opened = player.openMenu(desk).isPresent();
        record("lecternOpen", Mode.VIEW_ONLY, "opened=" + opened, !opened);
        player.closeContainer();
        lock.denied = false;
        for (Mode step : Mode.values()) {
            desk.setPage(0);
            open(desk, step);
            player.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(player.containerMenu.containerId, 2));
            record("page", step, "page=" + desk.getPage(), desk.getPage() == (step == Mode.ALLOW ? 1 : 0));
            player.closeContainer();
        }
        for (Mode step : Mode.values()) {
            LecternBlock.resetBookState(null, level, pos, level.getBlockState(pos), true);
            desk.setBook(book.copy());
            int before = player.getInventory().countItem(Items.WRITABLE_BOOK);
            open(desk, step);
            player.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(player.containerMenu.containerId, 3));
            int taken = player.getInventory().countItem(Items.WRITABLE_BOOK) - before;
            record("book", step, "desk=" + desk.getBook().getCount() + " taken=" + taken,
                    taken == (step == Mode.ALLOW ? 1 : 0) && desk.getBook().getCount() + taken == 1);
            player.closeContainer();
        }
    }

    private void furnace(ServerLevel level, BlockPos pos) {
        level.setBlock(pos, Blocks.FURNACE.defaultBlockState(), 2);
        var furnace = (Container) level.getBlockEntity(pos);
        var recipes = level.getServer().getRecipeManager();
        var glass = recipes.byKey(ResourceKey.create(Registries.RECIPE, Identifier.parse("minecraft:glass"))).orElseThrow();
        player.awardRecipes(List.of(glass));
        var displays = new ArrayList<RecipeDisplayEntry>();
        recipes.listDisplaysForRecipe(glass.id(), displays::add);
        player.getInventory().add(new ItemStack(Items.SAND, 12));
        for (Mode step : Mode.values()) {
            furnace.setItem(0, ItemStack.EMPTY);
            int before = player.getInventory().countItem(Items.SAND);
            open((MenuProvider) furnace, step);
            player.connection.handlePlaceRecipe(new ServerboundPlaceRecipePacket(
                    player.containerMenu.containerId, displays.getFirst().id(), false));
            int moved = before - player.getInventory().countItem(Items.SAND);
            record("furnace", step, "input=" + furnace.getItem(0).getCount() + " moved=" + moved,
                    moved == (step == Mode.ALLOW ? 1 : 0) && furnace.countItem(Items.SAND) == moved);
            player.closeContainer();
        }
    }

    private void open(MenuProvider menu, Mode step) {
        mode = step;
        require(player.openMenu(menu).isPresent(), "allowed to view");
    }

    private void record(String check, Mode step, String state, boolean pass) {
        if (step == Mode.REOPEN) {
            pass &= player.containerMenu.slots.getFirst().container == alternative && ((Container) alternative).isEmpty();
        }
        if (!pass) errors.add(check + "-" + step);
        if (step == Mode.REVOKE) require(mode == Mode.VIEW_ONLY, "revocation event missing");
        getLogger().info("WORLD_TRIAL special " + check + " " + step + " " + state + " ok=" + pass);
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("special " + reason);
    }
}
