package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.FurnaceMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** 只在官方客户端的主线程执行普通生存操作。无服务器命令，不改世界、背包或玩家位置。 */
public final class FirstDayClient {
    private static final AtomicBoolean pending = new AtomicBoolean();
    private record Step(String name, int limit, BooleanSupplier action) {}
    private final Queue<Step> steps = new ArrayDeque<>();
    Minecraft game;
    LocalPlayer player;
    private BlockPos base;
    private int age;
    private long tick = -1;
    private long start;
    private boolean ended;
    private boolean fuelAdded;
    private boolean sawFire;
    private final Consumer<FirstDayClient> route;

    private FirstDayClient(Consumer<FirstDayClient> route) { this.route = route; }

    public static void main(String[] args) {
        start(args, day -> {
            if ("play".equals(System.getProperty("play.phase"))) {
                require(day.player.getInventory().isEmpty(), "empty backpack");
                day.build();
            }
            day.verify();
        });
    }

    static void start(String[] args, Consumer<FirstDayClient> route) {
        if (!Files.isRegularFile(Path.of("first-day.trial")) || !args[args.length - 1].matches("127[.]0[.]0[.]1:[0-9]+")) {
            throw new IllegalArgumentException("local trial required");
        }
        var day = new FirstDayClient(route);
        Thread.ofPlatform().daemon().name("First day").start(() -> {
            while (true) {
                try { Thread.sleep(20); } catch (InterruptedException end) { return; }
                var client = Minecraft.getInstance();
                if (client != null && client.isRunning() && pending.compareAndSet(false, true)) {
                    client.execute(() -> {
                        try {
                            if (Files.exists(Path.of("stop.trial"))) client.stop();
                            else day.sample(client);
                        } catch (Throwable failure) {
                            day.ended = true;
                            System.out.println("DAY_ERROR " + failure.getClass().getName() + " " + failure.getMessage());
                            failure.printStackTrace();
                        } finally {
                            pending.set(false);
                        }
                    });
                }
            }
        });
        net.minecraft.client.main.Main.main(args);
    }

    private void sample(Minecraft client) {
        if (ended || client.level == null || client.player == null || client.gameMode == null
                || client.getConnection() == null || !client.getConnection().hasClientLoaded()) return;
        game = client;
        player = game.player;
        if (base != null && !player.isAlive()) throw new IllegalStateException("player died");
        if (player.tickCount == tick) return;
        tick = player.tickCount;
        if (base == null) {
            if (game.gui.screen() != null || !player.onGround()) return;
            require(game.gameMode.getPlayerMode() == GameType.SURVIVAL, "survival");
            base = player.blockPosition();
            mark("ready " + base.getX() + " " + base.getY() + " " + base.getZ());
            route.accept(this);
        }
        if (fuelAdded && !sawFire && menu() instanceof FurnaceMenu oven && oven.isLit()) {
            sawFire = true;
            mark("burning");
        }
        Step current = steps.element();
        if (age++ == 0) start = System.nanoTime();
        if (age > current.limit()) throw new IllegalStateException("timeout " + current.name() + " " + summary());
        if (current.action().getAsBoolean()) {
            mark("ok " + current.name() + " " + (System.nanoTime() - start) / 1000000);
            steps.remove();
            age = 0;
            if (steps.isEmpty()) {
                ended = true;
                mark("done");
            }
        }
    }

    static void mark(String text) { System.out.println("DAY_CLIENT " + System.currentTimeMillis() + " " + text); }
    static void require(boolean ok, String reason) { if (!ok) throw new IllegalStateException(reason); }
    AbstractContainerMenu menu() { return player.containerMenu; }
    private String summary() {
        var items = new StringBuilder();
        for (int i = 0; i < menu().slots.size(); i++) {
            var stack = menu().getSlot(i).getItem();
            if (!stack.isEmpty()) items.append(i).append('=').append(stack).append(' ');
        }
        return "at " + player.position() + " " + menu().getClass().getSimpleName() + " " + items + " cursor=" + menu().getCarried();
    }

    void action(String name, Runnable fn) {
        steps.add(new Step(name, 1, () -> { fn.run(); return true; }));
    }

    void waitFor(String name, BooleanSupplier test) { waitFor(name, 180, test); }
    void waitFor(String name, int limit, BooleanSupplier test) { steps.add(new Step(name, limit, test)); }

    void delay(int ticks) { steps.add(new Step("wait", ticks + 1, () -> age >= ticks)); }

    int count(Item item) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            var stack = player.getInventory().getItem(i);
            if (stack.is(item)) total += stack.getCount();
        }
        return total;
    }

    int slot(Item item) {
        for (int i = 0; i < menu().slots.size(); i++) {
            var slot = menu().getSlot(i);
            if (slot.container == player.getInventory() && slot.getItem().is(item)) return i;
        }
        throw new IllegalStateException("missing " + item + " " + summary());
    }

    void click(int slot, int button, ContainerInput input) {
        game.gameMode.handleContainerInput(menu().containerId, slot, button, input, player);
    }

    void select(Item item) {
        action("equip", () -> {
            int index = menu().getSlot(slot(item)).getContainerSlot();
            require(index < 9, "not in hotbar " + summary());
            player.getInventory().setSelectedSlot(index);
        });
        delay(3);
    }

    void look(Vec3 target) {
        Vec3 delta = target.subtract(player.getEyePosition());
        player.setYRot((float) Math.toDegrees(Math.atan2(-delta.x, delta.z)));
        player.setXRot((float) -Math.toDegrees(Math.atan2(delta.y, Math.hypot(delta.x, delta.z))));
    }

    private void aim(BlockPos pos) {
        action("aim", () -> look(Vec3.atCenterOf(pos)));
        delay(3);
    }

    void mine(String name, BlockPos pos, Block block) {
        aim(pos);
        steps.add(new Step(name, 240, () -> {
            if (age == 1) {
                require(game.level.getBlockState(pos).is(block), "source " + pos + " " + game.level.getBlockState(pos));
                mark("dig " + name);
                game.gameMode.startDestroyBlock(pos, Direction.UP);
            } else if (game.level.getBlockState(pos).isAir()) {
                game.gameMode.stopDestroyBlock();
                return true;
            } else game.gameMode.continueDestroyBlock(pos, Direction.UP);
            if (age % 5 == 1) player.swing(InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
            return false;
        }));
        delay(6);
    }

    void touch(BlockPos pos, Direction face) {
        Vec3 hit = Vec3.atCenterOf(pos).relative(face, .5);
        action("face", () -> look(hit));
        delay(3);
        action("use", () -> {
            var result = game.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, pos, false));
            require(result.consumesAction(), "action refused " + pos + " " + summary());
            player.swing(InteractionHand.MAIN_HAND, net.minecraft.world.item.component.SwingAnimation.DEFAULT, false);
        });
    }

    void place(String name, Item item, Block block, BlockPos pos) {
        select(item);
        touch(pos.below(), Direction.UP);
        waitFor(name, () -> game.level.getBlockState(pos).is(block));
        delay(5);
    }

    void capture(String name) { capture(name, () -> true); }

    void capture(String name, BooleanSupplier matches) {
        steps.add(new Step("frame_" + name, 10, () -> {
            require(matches.getAsBoolean(), "view changed before " + name);
            return age >= 9;
        }));
        var complete = new AtomicBoolean();
        action("view", () -> {
            require(matches.getAsBoolean(), "view changed at " + name);
            Screenshot.takeScreenshot(game.gameRenderer.mainRenderTarget(), image -> {
                try (image) {
                    image.writeToFile(Path.of("view-" + name + ".png"));
                    complete.set(true);
                } catch (java.io.IOException error) {
                    throw new IllegalStateException("view capture", error);
                }
            });
        });
        waitFor("view_" + name, () -> {
            require(matches.getAsBoolean(), "view changed during " + name);
            return complete.get();
        });
    }

    void close() {
        action("close", () -> player.closeContainer());
        waitFor("back", () -> game.gui.screen() == null && menu() == player.inventoryMenu);
        delay(4);
    }

    private void put(Item item, int... slots) {
        int[] source = new int[1];
        action("hold", () -> {
            require(menu().getCarried().isEmpty(), "cursor not empty");
            source[0] = slot(item);
            click(source[0], 0, ContainerInput.PICKUP);
        });
        for (int target : slots) {
            action("ingredient", () -> {
                require(menu().getCarried().is(item), "missing ingredient " + summary());
                if (!fuelAdded && menu() instanceof FurnaceMenu && target == 1 && item == Items.OAK_PLANKS) {
                    mark("fuel");
                    fuelAdded = true;
                }
                click(target, 1, ContainerInput.PICKUP);
            });
        }
        action("remainder", () -> {
            if (!menu().getCarried().isEmpty()) click(source[0], 0, ContainerInput.PICKUP);
        });
    }

    private void take(String name, Item product, int expected) {
        waitFor(name + "_recipe", () -> menu().getSlot(0).getItem().is(product));
        action("make", () -> click(0, 0, ContainerInput.QUICK_MOVE));
        waitFor(name, () -> count(product) == expected && menu().getCarried().isEmpty());
        delay(4);
    }

    void walkTo(String name, BlockPos at) {
        // 最远的访客出生点可能要走几十格，按路程留出正常步行时间。
        int budget = 90 + (int) Math.ceil(Math.sqrt(at.distSqr(base)) * 6);
        steps.add(new Step(name, budget, () -> {
            if (player.position().subtract(Vec3.atBottomCenterOf(at)).horizontalDistance() < .34) {
                game.options.keyUp.setDown(false);
                return true;
            }
            look(Vec3.atBottomCenterOf(at).add(0, 1.5, 0));
            game.options.keyUp.setDown(true);
            return false;
        }));
    }

    private void gather(Direction side, int height, Block block, int total) {
        boolean wood = block == Blocks.OAK_LOG;
        var at = base.relative(side, 3);
        for (int y = height - 1; y >= 0; y--) {
            mine(wood ? "log" : "stone", at.above(y), block);
        }
        walkTo("pickup", at);
        delay(12);
        waitFor(wood ? "wood_stock" : "stone_stock", () -> {
            Item material = wood ? Items.OAK_LOG : Items.COBBLESTONE;
            if (count(material) == total) {
                game.options.keyUp.setDown(false);
                return true;
            }
            ItemEntity nearest = null;
            for (var entity : game.level.entitiesForRendering()) {
                if (entity instanceof ItemEntity drop && !drop.isRemoved() && drop.getItem().is(material)
                        && drop.distanceToSqr(player) <= 64 && (nearest == null
                            || drop.distanceToSqr(player) < nearest.distanceToSqr(player))) nearest = drop;
            }
            if (nearest != null) {
                Vec3 target = nearest.position();
                look(new Vec3(target.x, player.getEyeY(), target.z));
                game.options.keyUp.setDown(player.position().subtract(target).horizontalDistance() > .35);
                if (age == 1 || age % 20 == 0) mark("collect " + material + " " + nearest.position());
            } else game.options.keyUp.setDown(false);
            return false;
        });
        walkTo("walk_home", base);
        delay(10);
        waitFor("center", () -> player.blockPosition().equals(base));
    }

    private void build() {
        aim(base.north(3).above());
        capture("start");
        gather(Direction.NORTH, 4, Blocks.OAK_LOG, 4);
        gather(Direction.WEST, 3, Blocks.OAK_LOG, 7);
        action("inventory", () -> game.gui.setScreen(new InventoryScreen(player)));
        delay(4);
        put(Items.OAK_LOG, 1, 1, 1, 1, 1);
        take("planks", Items.OAK_PLANKS, 20);
        put(Items.OAK_PLANKS, 1, 2, 3, 4);
        take("table", Items.CRAFTING_TABLE, 1);
        put(Items.OAK_PLANKS, 1, 3);
        take("sticks", Items.STICK, 4);
        close();
        place("place_table", Items.CRAFTING_TABLE, Blocks.CRAFTING_TABLE, base.north());
        touch(base.north(), Direction.SOUTH);
        waitFor("workbench", () -> menu() instanceof CraftingMenu);
        put(Items.OAK_PLANKS, 1, 2, 3);
        put(Items.STICK, 5, 8);
        take("pick", Items.WOODEN_PICKAXE, 1);
        capture("workbench");
        put(Items.OAK_PLANKS, 1, 2, 3, 4, 6, 7, 8, 9);
        take("chest", Items.CHEST, 1);
        close();
        select(Items.WOODEN_PICKAXE);
        gather(Direction.EAST, 4, Blocks.STONE, 4);
        gather(Direction.SOUTH, 4, Blocks.STONE, 8);
        touch(base.north(), Direction.SOUTH);
        waitFor("workbench", () -> menu() instanceof CraftingMenu);
        put(Items.COBBLESTONE, 1, 2, 3, 4, 6, 7, 8, 9);
        take("furnace", Items.FURNACE, 1);
        close();
        place("place_chest", Items.CHEST, Blocks.CHEST, base.west());
        place("place_furnace", Items.FURNACE, Blocks.FURNACE, base.east());
        touch(base.east(), Direction.WEST);
        waitFor("oven", () -> menu() instanceof FurnaceMenu);
        put(Items.OAK_LOG, 0, 0);
        put(Items.OAK_PLANKS, 1, 1);
        steps.add(new Step("first_charcoal", 390, () -> sawFire && menu().getSlot(2).getItem().is(Items.CHARCOAL)));
        steps.add(new Step("second_charcoal", 390, () -> menu().getSlot(2).getItem().is(Items.CHARCOAL)
                && menu().getSlot(2).getItem().getCount() == 2));
        capture("charcoal");
        action("take_charcoal", () -> click(2, 0, ContainerInput.QUICK_MOVE));
        waitFor("charcoal_stock", () -> count(Items.CHARCOAL) == 2);
        close();
        touch(base.west(), Direction.EAST);
        waitFor("stash", () -> menu() instanceof ChestMenu);
        action("deposit", () -> click(slot(Items.CHARCOAL), 0, ContainerInput.QUICK_MOVE));
        waitFor("stored", this::chest);
        close();
    }

    private boolean chest() {
        return menu() instanceof ChestMenu && menu().getSlot(0).getItem().is(Items.CHARCOAL)
                && menu().getSlot(0).getItem().getCount() == 2 && count(Items.CHARCOAL) == 0;
    }

    private void verify() {
        waitFor("home", () -> game.level.getBlockState(base.north()).is(Blocks.CRAFTING_TABLE)
                && game.level.getBlockState(base.east()).is(Blocks.FURNACE)
                && game.level.getBlockState(base.west()).is(Blocks.CHEST)
                && count(Items.STICK) == 2 && count(Items.OAK_PLANKS) == 1 && count(Items.WOODEN_PICKAXE) == 1);
        touch(base.east(), Direction.WEST);
        waitFor("furnace_empty", () -> menu() instanceof FurnaceMenu && menu().getSlot(0).getItem().isEmpty()
                && menu().getSlot(1).getItem().isEmpty() && menu().getSlot(2).getItem().isEmpty());
        close();
        touch(base.west(), Direction.EAST);
        waitFor("verify_chest", this::chest);
        capture("chest");
        close();
        action("look_home", () -> look(Vec3.atCenterOf(base.north()).add(0, .32, 0)));
        capture("home");
        action("ready_to_leave", () -> require(player.isAlive() && menu().getCarried().isEmpty(), "alive and empty cursor"));
    }
}
