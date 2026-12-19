package cn.hotcoco.cocoheart.verify;

import ca.spottedleaf.moonrise.patches.chunk_system.io.MoonriseRegionFileIO;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket;
import net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HopperBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Container;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** 只在临时平坦世界运行。三个角色实际登录，两个客户端点击同一个窗口。 */
public final class ItemTrial extends JavaPlugin implements Listener {
    private static final NamespacedKey KEY = new NamespacedKey("cocoheart_trial", "parcel");
    private static final Set<String> NAMES = Set.of("CocoA", "CocoB", "CocoC");
    private final ThreadLocal<Item> plannedPickup = new ThreadLocal<>();
    private final Set<String> joined = ConcurrentHashMap.newKeySet();
    private final Set<String> checked = ConcurrentHashMap.newKeySet();
    private final Set<String> race = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean arenaChecked = new AtomicBoolean();
    private String phase;
    private World world;
    private int step;
    private int deathCount;
    private final boolean books = java.nio.file.Files.exists(java.nio.file.Path.of("books.trial"));
    private final boolean recipe = java.nio.file.Files.exists(java.nio.file.Path.of("recipe.trial"));

    @Override
    public void onEnable() {
        world = Bukkit.getWorlds().getFirst();
        phase = System.getProperty("cocoheart.items", "");
        require(world.getName().equals("cocoheart_trial_items") && Bukkit.getIp().equals("127.0.0.1")
                && Set.of("seed", "players", "chunks", "leave", "read", "transit", "contest", "hopper", "recipe-player", "recipe-chunk", "book-player", "book-chunk").contains(phase),
                "wrong fixture");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            for (int x = 0; x <= 2; x++) world.setChunkForceLoaded(x, 0, true);
        });
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    private static ItemStack parcel(Material material, int count, String id) {
        var stack = new ItemStack(material, count);
        stack.editMeta(meta -> meta.getPersistentDataContainer().set(KEY, PersistentDataType.STRING, id));
        return stack;
    }

    private void record(String owner, int slot, ItemStack stack) {
        if (stack == null || stack.getType().isAir()) return;
        String id = stack.getPersistentDataContainer().get(KEY, PersistentDataType.STRING);
        if (id != null && books && stack.getType() == Material.WRITABLE_BOOK) {
            var book = (org.bukkit.inventory.meta.BookMeta) stack.getItemMeta();
            require(book.getPageCount() == 1 && ("story-" + id).equals(book.getPage(1)), "book content " + id);
        }
        if (id != null) {
            getLogger().info("PARCEL " + id + " " + stack.getType().name() + " " + owner
                    + " " + slot + " " + stack.getAmount());
        }
    }

    private void inventory(String owner, Inventory inventory) {
        for (int slot = 0; slot < inventory.getSize(); slot++) record(owner, slot, inventory.getItem(slot));
    }

    private Inventory container(int x, int z) {
        return ((Container) world.getBlockAt(x, -60, z).getState()).getInventory();
    }

    private Entity vehicle(boolean boat) {
        var matches = world.getNearbyEntities(new Location(world, 14, -59, 8), 12, 8, 8).stream()
                .filter(e -> boat ? e instanceof ChestBoat : e instanceof StorageMinecart).toList();
        require(matches.size() == 1, "vehicle count " + matches.size());
        return matches.getFirst();
    }

    private ServerLevel level() {
        return ((CraftWorld) world).getHandle();
    }

    private static final List<Material> STATIONS = List.of(Material.SHULKER_BOX, Material.DROPPER,
            Material.DISPENSER, Material.CRAFTER, Material.FURNACE, Material.BLAST_FURNACE, Material.SMOKER);

    private void stations(Player p) {
        var user = ((CraftPlayer) p).getHandle();
        p.openInventory(container(12, 8));
        for (int empty = 0; empty < 10000; ++empty) {
            user.containerMenu.clicked(10, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, user);
        }
        checkEmptyClicks();
        p.closeInventory();
        for (int i = 0; i < STATIONS.size(); i++) {
            var pos = new BlockPos(3 + i, -60, 12);
            user.openMenu((MenuProvider) level().getBlockEntity(pos));
            var menu = user.containerMenu;
            require(menu != user.inventoryMenu && menu.slots.getFirst().hasItem(), "station not open " + i);
            menu.clicked(0, 0, net.minecraft.world.inventory.ContainerInput.QUICK_MOVE, user);
            require(!menu.slots.getFirst().hasItem(), "station not emptied " + i);
            p.closeInventory();
        }
    }

    private void checkEmptyClicks() {
        try {
            var server = level().getServer();
            var transfers = server.getClass().getField("cocoheart$items").get(server);
            var field = transfers.getClass().getDeclaredField("groups");
            field.setAccessible(true);
            var book = field.get(transfers);
            var member = book.getClass().getDeclaredField("pending");
            member.setAccessible(true);
            synchronized (book) {
                int count = ((java.util.Map<?, ?>) member.get(book)).size();
                getLogger().info("EMPTY_CLICK rounds=10000 pending=" + count);
            }
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static final List<BlockPos> DESKS = List.of(
            new BlockPos(12, -60, 9), new BlockPos(13, -60, 9), new BlockPos(5, -60, 8));

    private void prepareDesks() {
        for (int i = 0; i < DESKS.size(); i++) {
            var pos = DESKS.get(i);
            level().setBlock(pos, Blocks.LECTERN.defaultBlockState().setValue(LecternBlock.HAS_BOOK, i != 0), 2);
            String label = List.of("place", "take", "full").get(i);
            var book = parcel(Material.WRITABLE_BOOK, 1, label);
            book.editMeta(org.bukkit.inventory.meta.BookMeta.class, meta -> meta.setPages("story-" + label));
            if (i == 0) player("CocoA").getInventory().setItem(0, book);
            else ((InventoryHolder) world.getBlockAt(pos.getX(), pos.getY(), pos.getZ()).getState())
                    .getInventory().setItem(0, book);
        }
        var bag = player("CocoC").getInventory();
        for (int i = 0; i < 36; i++) {
            if (bag.getItem(i) == null) bag.setItem(i, new ItemStack(Material.COBBLESTONE, 64));
        }
    }

    @EventHandler
    public void bookDrop(org.bukkit.event.player.PlayerDropItemEvent event) {
        if (books && event.getItemDrop().getItemStack().getType() == Material.WRITABLE_BOOK) {
            // 只延长拾取等待，避免重开时旁边的角色捡走用于核对的书。
            event.getItemDrop().setPickupDelay(6000);
        }
    }

    private void moveBooks() {
        require(books, "book fixture");
        var actor = ((CraftPlayer) player("CocoA")).getHandle();
        var pos = DESKS.getFirst();
        require(LecternBlock.tryPlaceBook(actor, level(), pos, level().getBlockState(pos),
                actor.getMainHandItem()), "book not placed");
        for (int i = 1; i < 3; i++) {
            var user = ((CraftPlayer) player(i == 1 ? "CocoB" : "CocoC")).getHandle();
            require(user.openMenu((LecternBlockEntity) level().getBlockEntity(DESKS.get(i))).isPresent(), "open desk");
            user.connection.handleContainerButtonClick(new ServerboundContainerButtonClickPacket(user.containerMenu.containerId, 3));
            user.closeContainer();
        }
        inspectWorld();
        for (String name : NAMES) inspectPlayer(player(name));
        if (phase.equals("book-player")) {
            for (String name : NAMES) player(name).saveData();
        } else {
            level().moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(0, 0).save(false);
            MoonriseRegionFileIO.flush(level());
        }
        interruptHere(phase);
    }

    private void fillFurnace() {
        require(recipe, "missing recipe fixture");
        var actor = player("CocoA");
        var user = ((CraftPlayer) actor).getHandle();
        var recipes = level().getServer().getRecipeManager();
        var glass = recipes.byKey(ResourceKey.create(Registries.RECIPE, Identifier.parse("minecraft:glass"))).orElseThrow();
        user.awardRecipes(List.of(glass));
        var displays = new ArrayList<RecipeDisplayEntry>();
        recipes.listDisplaysForRecipe(glass.id(), displays::add);
        var furnace = level().getBlockEntity(new BlockPos(12, -60, 9));
        require(user.openMenu((MenuProvider) furnace).isPresent(), "recipe window");
        user.connection.handlePlaceRecipe(new ServerboundPlaceRecipePacket(
                user.containerMenu.containerId, displays.getFirst().id(), true));
        actor.closeInventory();
        inspectWorld();
        for (String name : NAMES) inspectPlayer(player(name));
        if (phase.equals("recipe-player")) {
            actor.saveData();
        } else {
            level().moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(0, 0).save(false);
            MoonriseRegionFileIO.flush(level());
        }
        interruptHere(phase);
    }

    private void setup() {
        if (recipe) {
            // 无燃料，自动填入沙子时原料和成品都须回到操作者背包。
            world.getBlockAt(12, -60, 9).setType(Material.FURNACE, false);
            var furnace = container(12, 9);
            furnace.setItem(0, parcel(Material.RAW_COPPER, 4, "returnInput"));
            furnace.setItem(2, parcel(Material.STONE, 3, "output"));
            player("CocoA").getInventory().setItem(2, parcel(Material.SAND, 7, "load"));
        }
        if (Boolean.getBoolean("cocoheart.stations")) {
            for (int i = 0; i < STATIONS.size(); i++) {
                world.getBlockAt(3 + i, -60, 12).setType(STATIONS.get(i), false);
                container(3 + i, 12).setItem(0, parcel(Material.PAPER, i + 1, "unit" + i));
            }
        }
        world.getBlockAt(12, -60, 8).setType(Material.CHEST, false);
        var chest = container(12, 8);
        chest.setItem(0, parcel(Material.EMERALD, 13, "race"));
        chest.setItem(1, parcel(Material.DIAMOND, 5, "swap"));
        chest.setItem(2, parcel(Material.LAPIS_LAZULI, 7, "cursor"));
        chest.setItem(3, parcel(Material.REDSTONE, 11, "denied"));
        world.getBlockAt(31, -59, 8).setType(Material.REDSTONE_BLOCK, false);
        var hopper = Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.FACING, Direction.EAST)
                .setValue(HopperBlock.ENABLED, false);
        level().setBlock(new BlockPos(31, -60, 8), hopper, 2);
        world.getBlockAt(32, -60, 8).setType(Material.BARREL, false);
        container(31, 8).setItem(0, parcel(Material.COPPER_INGOT, 17, "hopper"));
        ((HopperBlockEntity) level().getBlockEntity(new BlockPos(31, -60, 8))).setCooldown(99999);
        for (boolean boat : new boolean[] {false, true}) {
            var entity = world.spawnEntity(new Location(world, boat ? 9.5 : 11.5, -59.5, 9.5),
                    boat ? EntityType.OAK_CHEST_BOAT : EntityType.CHEST_MINECART);
            entity.setGravity(false);
            entity.setInvulnerable(true);
            var cargo = ((InventoryHolder) entity).getInventory();
            cargo.setItem(0, parcel(boat ? Material.QUARTZ : Material.AMETHYST_SHARD, boat ? 15 : 9,
                    boat ? "boat" : "cart"));
            cargo.setItem(5, parcel(Material.CLAY_BALL, boat ? 2 : 3, boat ? "boatStay" : "cartStay"));
        }
        player("CocoA").getInventory().setItem(4, parcel(Material.GOLD_INGOT, 3, "hotbar"));
        player("CocoC").getInventory().setItem(6, parcel(Material.IRON_INGOT, 19, "death"));
        if (books) prepareDesks();
        if (Boolean.getBoolean("cocoheart.extraSlots")) {
            player("CocoC").getInventory().setBoots(parcel(Material.LEATHER_BOOTS, 1, "boots"));
            player("CocoC").getInventory().setItemInOffHand(parcel(Material.GLOWSTONE_DUST, 2, "offhand"));
        }
    }

    private Player player(String name) {
        var player = Bukkit.getPlayerExact(name);
        require(player != null && Bukkit.isOwnedByCurrentRegion(player), "player away from test site " + name);
        return player;
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        require(NAMES.contains(p.getName()), "unexpected player");
        p.getScheduler().runDelayed(this, task -> {
            if (phase.equals("read")) {
                inspectPlayer(p);
                ready(p.getName());
            } else if (phase.equals("seed")) {
                double x = p.getName().equals("CocoC") ? 5.5 : 12.5;
                p.teleportAsync(new Location(world, x, -60, 6.5)).thenAccept(success -> {
                    if (success) ready(p.getName());
                });
            } else {
                ready(p.getName());
            }
        }, null, 8);
    }

    private void ready(String name) {
        if (!joined.add(name) || joined.size() != NAMES.size() || !arenaChecked.compareAndSet(false, true)) return;
        Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, task -> {
            if (phase.equals("seed")) {
                setup();
                for (String who : NAMES) inspectPlayer(player(who));
                inspectWorld();
                if (Boolean.getBoolean("cocoheart.fresh")) {
                    container(12, 8).clear();
                    container(31, 8).clear();
                    ((InventoryHolder) vehicle(false)).getInventory().clear();
                    ((InventoryHolder) vehicle(true)).getInventory().clear();
                    vehicle(false).remove();
                    vehicle(true).remove();
                    world.getBlockAt(12, -60, 8).setType(Material.BARREL, false);
                    world.getBlockAt(31, -60, 8).setType(Material.AIR, false);
                }
                done();
            } else if (phase.equals("read")) {
                inspectWorld();
                done();
            } else if (phase.equals("book-player") || phase.equals("book-chunk")) {
                moveBooks();
            } else if (phase.equals("recipe-player") || phase.equals("recipe-chunk")) {
                fillFurnace();
            } else if (phase.equals("hopper")) {
                moveCopper();
            } else {
                if (Boolean.getBoolean("cocoheart.fresh")) {
                    setup();
                    if (phase.equals("players")) newDoubleChest();
                }
                if (Boolean.getBoolean("cocoheart.stations")) stations(player("CocoA"));
                var chest = container(12, 8);
                for (String who : List.of("CocoA", "CocoB")) {
                    var p = player(who);
                    p.openInventory(chest);
                    window(p, "RACE");
                }
            }
        }, 12);
    }

    private void window(Player player, String command) {
        var menu = ((CraftPlayer) player).getHandle().containerMenu;
        getLogger().info("ITEM_WINDOW " + command + " " + player.getName() + " " + menu.containerId + " " + menu.getStateId());
    }

    private void openVehicle(Player player, boolean boat) {
        var entity = ((CraftEntity) vehicle(boat)).getHandle();
        ((CraftPlayer) player).getHandle().openMenu((MenuProvider) entity);
        window(player, boat ? "BOAT" : "CART");
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        Player p = (Player) event.getWhoClicked();
        if (step == 0) {
            require(event.isShiftClick() && event.getRawSlot() == 0, "not a shift click");
            race.add(p.getName());
            if (race.size() != 2) return;
            if (phase.equals("contest")) {
                // 第二人的操作还在事件中。只保存第一个角色，随即中断，不能执行第二次交付。
                String winner = p.getName().equals("CocoA") ? "CocoB" : "CocoA";
                player(winner).saveData();
                inspectWorld();
                for (String name : NAMES) inspectPlayer(player(name));
                interruptHere("second_click");
                return;
            }
        } else if (step == 1) {
            require(event.getRawSlot() == 1 && event.getHotbarButton() == 4, "wrong number key");
        } else if (step == 2) {
            require(event.getRawSlot() == 3, "wrong protected slot");
            event.setCancelled(true);
        } else if (step == 5) {
            require(event.getRawSlot() == 2, "wrong cursor slot");
        } else {
            require(event.getRawSlot() == 0 && event.isShiftClick(), "wrong cargo slot");
        }
        step++;
        Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, ignored -> next(), 2);
    }

    private void next() {
        var a = player("CocoA");
        var b = player("CocoB");
        switch (step) {
            case 1 -> window(a, "SWAP");
            case 2 -> window(a, "CANCEL");
            case 3 -> openVehicle(a, false);
            case 4 -> openVehicle(a, true);
            case 5 -> window(b, "CURSOR");
            case 6 -> finishActions(a, b);
            default -> throw new IllegalStateException("unknown step");
        }
    }

    @EventHandler
    public void holdDrop(EntityPickupItemEvent event) {
        if (Boolean.getBoolean("cocoheart.portalDrop") && phase.equals("players")
                && event.getItem().getWorld() != world && event.getEntity().getName().equals("CocoA")) return;
        if (plannedPickup.get() == event.getItem() && event.getEntity() == player("CocoA")) {
            getLogger().info("DRIFT_ATTEMPT x=" + event.getItem().getLocation().getBlockX() + " z="
                    + event.getItem().getLocation().getBlockZ() + " accepted=true");
            return;
        }
        if (event.getItem().getItemStack().getPersistentDataContainer().has(KEY)) event.setCancelled(true);
    }

    @EventHandler
    public void death(PlayerDeathEvent event) {
        if (event.getPlayer().getName().equals("CocoC")) deathCount++;
    }

    @EventHandler
    public void leaving(com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent event) {
        if (phase.equals("transit") && step == 6 && event.getWorld() == world
                && event.getEntity() instanceof CraftPlayer p && p.getName().equals("CocoA")
                && p.getHandle().getRemovalReason() == net.minecraft.world.entity.Entity.RemovalReason.CHANGED_DIMENSION) {
            interruptHere("left_origin");
        }
    }

    private void interruptHere(String point) {
        // 专用测试进程会在这里被关闭。若控制器没有响应，明确报错，禁止算作中断通过。
        getLogger().info("ITEM_BOUNDARY " + point);
        done();
        try {
            Thread.sleep(2500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        throw new IllegalStateException("trial controller missed the interruption window");
    }

    @EventHandler
    public void beforeHopper(org.bukkit.event.inventory.InventoryMoveItemEvent event) {
        if (!phase.equals("hopper") || event.getItem().getType() != Material.COPPER_INGOT) return;
        inspectWorld();
        for (String name : NAMES) inspectPlayer(player(name));
        level().moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(1, 0).save(false);
        MoonriseRegionFileIO.flush(level());
        interruptHere("hopper_offer");
    }

    private void moveCopper() {
        var pos = new BlockPos(31, -60, 8);
        var hopper = (HopperBlockEntity) level().getBlockEntity(pos);
        hopper.setCooldown(0);
        HopperBlockEntity.pushItemsTick(level(), pos,
                level().getBlockState(pos).setValue(HopperBlock.ENABLED, true), hopper);
        hopper.setCooldown(99999);
    }

    private void finishActions(Player a, Player b) {
        a.closeInventory();
        moveCopper();
        if (Boolean.getBoolean("cocoheart.ride")) {
            var boat = vehicle(true);
            require(boat.addPassenger(a), "could not mount cargo boat");
            require(!boat.addPassenger(b) && boat.getPassengers().equals(List.of(a)), "second cargo rider accepted");
            var handle = ((CraftEntity) boat).getHandle();
            handle.setPos(18.5, -59.5, 9.5);
            handle.positionRider(((CraftPlayer) a).getHandle());
            require(a.isInsideVehicle() && handle.chunkPosition().x() == 1, "did not cross while riding");
        }
        player("CocoC").setHealth(0);
        if (Boolean.getBoolean("cocoheart.portalDrop")) {
            var end = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.THE_END)
                    .findFirst().orElseThrow();
            for (var entity : world.getChunkAt(0, 0).getEntities()) {
                if (!(entity instanceof Item item) || item.getItemStack().getType() != Material.IRON_INGOT) continue;
                item.setGravity(false);
                item.setPickupDelay(10000);
                item.teleportAsync(new Location(end, 8.5, 96.0, 8.5)).thenAccept(ok -> {
                    require(ok, "drop transfer failed");
                    a.getScheduler().run(this, task -> completeActions(a, b), null);
                });
                return;
            }
            throw new IllegalStateException("no death item");
        }
        completeActions(a, b);
    }

    private void completeActions(Player a, Player b) {
        if (java.nio.file.Files.isRegularFile(java.nio.file.Path.of("settled.trial"))) {
            player("CocoC").saveData();
            level().moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(0, 0).save(false);
            Bukkit.getAsyncScheduler().runNow(this, task -> {
                MoonriseRegionFileIO.flush(level());
                a.getScheduler().run(this, next -> afterInitialSave(a, b), null);
            });
        } else {
            afterInitialSave(a, b);
        }
    }

    private void pickUpDriftingIron(net.minecraft.world.entity.item.ItemEntity drop, Player actor) {
        var item = (Item) drop.getBukkitEntity();
        require(item.getWorld() == world && Bukkit.isOwnedByCurrentRegion(item) && actor == player("CocoA")
                && Bukkit.isOwnedByCurrentRegion(actor) && !drop.isRemoved()
                && drop.chunkPosition().x() == 1 && drop.chunkPosition().z() == 0
                && item.getItemStack().getType() == Material.IRON_INGOT && item.getItemStack().getAmount() == 19
                && "death".equals(item.getItemStack().getPersistentDataContainer().get(KEY, PersistentDataType.STRING)),
                "wrong drifting item, owner or chunk");
        // 只对本次拾取暂时放行。实体本身在等磁盘时可以继续移动，不能靠固定方块坐标选人或选货。
        drop.setNoPickUpDelay();
        plannedPickup.set(item);
        try {
            drop.playerTouch(((CraftPlayer) actor).getHandle());
        } finally {
            plannedPickup.remove();
        }
        require(drop.isRemoved(), "expected pickup from second chunk");
        getLogger().info("DRIFT_PICKED x=" + drop.blockPosition().getX() + " z=" + drop.blockPosition().getZ());
    }

    private void afterInitialSave(Player a, Player b) {
        if (Boolean.getBoolean("cocoheart.drift")) {
            int picked = 0;
            for (var entity : world.getChunkAt(0, 0).getEntities()) {
                if (!(entity instanceof Item item) || item.getItemStack().getType() != Material.IRON_INGOT) continue;
                var drop = (net.minecraft.world.entity.item.ItemEntity) ((CraftEntity) item).getHandle();
                drop.setPos(17.5, -60, 8.5);
                require(drop.chunkPosition().x() == 1, "drop did not move");
                if (java.nio.file.Files.isRegularFile(java.nio.file.Path.of("save-next.trial"))) {
                    drop.setNoGravity(true);
                    boolean moving = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("moving-pickup.trial"));
                    if (moving) drop.setDeltaMovement(0.65, 0, 0);
                    drop.setPickUpDelay(10000);
                    level().moonrise$getChunkTaskScheduler().chunkHolderManager.getChunkHolder(1, 0).save(false);
                    Bukkit.getAsyncScheduler().runNow(this, waiting -> {
                        MoonriseRegionFileIO.flush(level());
                        a.getScheduler().runDelayed(this, next -> {
                            getLogger().info("DRIFT_READY x=" + drop.blockPosition().getX() + " z=" + drop.blockPosition().getZ());
                            if (moving) require(drop.blockPosition().getX() > 17, "test item did not move");
                            pickUpDriftingIron(drop, a);
                            afterPickup(a, b);
                        }, null, moving ? 4 : 1);
                    });
                    return;
                }
                pickUpDriftingIron(drop, a);
                picked++;
            }
            require(picked == 1, "expected one pickup");
        }
        afterPickup(a, b);
    }

    private void afterPickup(Player a, Player b) {
        require(deathCount == 1 && b.getItemOnCursor().getAmount() == 7, "missing death or cursor");
        inspectWorld();
        for (String who : List.of("CocoB", "CocoC")) inspectPlayer(player(who));

        // 故意只让一侧先完成写盘。分开测试两种落盘顺序，保留未写的一侧作为对照。
        if (!phase.equals("leave")) {
            var manager = level().moonrise$getChunkTaskScheduler().chunkHolderManager;
            if (phase.equals("players")) {
                manager.getChunkHolder(2, 0).save(false);
                b.saveData();
                player("CocoC").saveData();
            } else {
                manager.getChunkHolder(0, 0).save(false);
                manager.getChunkHolder(1, 0).save(false);
            }
            MoonriseRegionFileIO.flush(level());
        }
        if (Boolean.getBoolean("cocoheart.ride")) {
            a.saveData();
            inspectPlayer(a);
            done();
            return;
        }
        var destination = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == World.Environment.THE_END)
                .findFirst().orElseThrow();
        a.setAllowFlight(true);
        a.setFlying(true);
        if (phase.equals("transit")) inspectPlayer(a);
        a.teleportAsync(new Location(destination, 8.5, 96, 8.5)).thenAccept(success -> {
            if (success) a.getScheduler().runDelayed(this, task -> {
                require(a.getWorld() == destination, "world transfer failed");
                if (Boolean.getBoolean("cocoheart.portalDrop")) {
                    int picked = 0;
                    for (var entity : destination.getNearbyEntities(a.getLocation(), 6, 6, 6)) {
                        if (!(entity instanceof Item item) || item.getItemStack().getType() != Material.IRON_INGOT) continue;
                        var drop = (net.minecraft.world.entity.item.ItemEntity) ((CraftEntity) item).getHandle();
                        drop.setNoPickUpDelay();
                        drop.playerTouch(((CraftPlayer) a).getHandle());
                        require(drop.isRemoved(), "pickup in end");
                        picked++;
                    }
                    require(picked == 1, "missing drop in end");
                }
                if (phase.equals("players")) a.saveData();
                inspectPlayer(a);
                done();
            }, null, 3);
        });
    }

    private void newDoubleChest() {
        var base = Blocks.CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH);
        var left = new BlockPos(15, -60, 9);
        var right = left.east();
        level().setBlock(left, base.setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                net.minecraft.world.level.block.state.properties.ChestType.LEFT), 2);
        level().setBlock(right, base.setValue(net.minecraft.world.level.block.ChestBlock.TYPE,
                net.minecraft.world.level.block.state.properties.ChestType.RIGHT), 2);
        var actor = ((CraftPlayer) player("CocoA")).getHandle();
        ((net.minecraft.world.Container) level().getBlockEntity(right)).setItem(0,
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BRICK, 2));
        actor.openMenu(level().getBlockState(right).getMenuProvider(level(), right));
        var menu = actor.containerMenu;
        require(menu.slots.getFirst().container instanceof net.minecraft.world.CompoundContainer, "not paired");
        int changed = menu.slots.getFirst().hasItem() ? 0 : 27;
        menu.clicked(changed, 0, net.minecraft.world.inventory.ContainerInput.QUICK_MOVE, actor);
        require(!menu.slots.get(changed).hasItem(), "did not empty half");
        actor.closeContainer();
    }

    private void inspectWorld() {
        if (Boolean.getBoolean("cocoheart.fresh") && phase.equals("read")) {
            require(world.getBlockAt(15, -60, 9).getType() == Material.CHEST
                    && world.getBlockAt(16, -60, 9).getType() == Material.CHEST
                    && container(15, 9).getSize() == 54, "double chest missing half");
            getLogger().info("PAIR_READ both=true slots=54");
        }
        if (Boolean.getBoolean("cocoheart.stations")) {
            for (int i = 0; i < STATIONS.size(); i++) inventory("station" + i, container(3 + i, 12));
        }
        if (books) {
            for (int i = 0; i < DESKS.size(); i++) {
                var pos = DESKS.get(i);
                var desk = (LecternBlockEntity) level().getBlockEntity(pos);
                require(desk.hasBook() == level().getBlockState(pos).getValue(LecternBlock.HAS_BOOK), "book state " + i);
                inventory("desk" + (char) ('A' + i),
                        ((InventoryHolder) world.getBlockAt(pos.getX(), pos.getY(), pos.getZ()).getState()).getInventory());
            }
        }
        if (recipe) inventory("furnace", container(12, 9));
        inventory("chest", container(12, 8));
        inventory("source", container(31, 8));
        inventory("target", container(32, 8));
        inventory("cart", ((InventoryHolder) vehicle(false)).getInventory());
        inventory("boat", ((InventoryHolder) vehicle(true)).getInventory());
        if (Boolean.getBoolean("cocoheart.ride") && !phase.equals("seed")) {
            var boat = vehicle(true);
            require(boat.getLocation().getBlockX() >> 4 == 1
                    && boat.getPassengers().equals(List.of(player("CocoA"))), "cargo rider or chunk mismatch");
        }
        for (var e : world.getNearbyEntities(new Location(world, 8, -60, 8), 15, 18, 15)) {
            if (e instanceof Item drop) record("ground", 0, drop.getItemStack());
        }
    }

    private void inspectPlayer(Player player) {
        require(checked.add(player.getName()), "duplicate player result");
        if (Boolean.getBoolean("cocoheart.portalDrop") && phase.equals("read") && player.getName().equals("CocoA")) {
            for (var entity : player.getWorld().getNearbyEntities(player.getLocation(), 8, 8, 8)) {
                if (entity instanceof Item item) record("endGround", 0, item.getItemStack());
            }
        }
        inventory(player.getName(), player.getInventory());
        record(player.getName() + "Cursor", 0, player.getItemOnCursor());
        getLogger().info("ITEM_PLAYER " + player.getName() + " " + player.getWorld().getEnvironment());
    }

    private void done() {
        getLogger().info("ITEM_TRIAL_DONE " + phase);
    }
}
