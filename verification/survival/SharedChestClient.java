package cn.hotcoco.cocoheart.verify;

import static cn.hotcoco.cocoheart.verify.FirstDayClient.mark;
import static cn.hotcoco.cocoheart.verify.FirstDayClient.require;

import com.google.gson.Gson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** 两名普通玩家延续同一世界。同步文件只约定下一次操作时机，不传递物品或世界状态。 */
public final class SharedChestClient {
    private final FirstDayClient ui;
    private final BlockPos home;
    private final boolean owner;
    private final boolean revisit;
    private int latestCoal = -1;

    public static void main(String[] args) {
        FirstDayClient.start(args, ui -> new SharedChestClient(ui).play());
    }

    private SharedChestClient(FirstDayClient ui) {
        this.ui = ui;
        String name = ui.player.getName().getString();
        owner = name.equals("CocoStart");
        require(owner || name.equals("CocoVisit"), "trial name");
        String phase = System.getProperty("play.phase");
        revisit = phase.equals("again");
        require(phase.equals("share") || revisit, "trial phase");
        home = new BlockPos(Integer.getInteger("play.x"), Integer.getInteger("play.y"), Integer.getInteger("play.z"));
        require(ui.player.blockPosition().distSqr(home) < 1600, "unexpected spawn");
        require(Files.isRegularFile(Path.of("..", "shared-world.trial")), "test folder");
    }

    private void play() {
        if (!revisit && !owner) {
            require(ui.player.getInventory().isEmpty(), "visitor starts empty");
            visit();
        }
        BlockPos spot = owner ? home : home.west().south();
        ui.waitFor("at_home", () -> ui.player.blockPosition().equals(spot)
                && ui.game.level.getBlockState(home.west()).is(Blocks.CHEST)
                && ui.game.level.getBlockState(home.north()).is(Blocks.CRAFTING_TABLE)
                && ui.game.level.getBlockState(home.east()).is(Blocks.FURNACE));
        ui.waitFor("together", 1800, () -> ui.game.level.players().stream().anyMatch(p ->
                p.getName().getString().equals(owner ? "CocoVisit" : "CocoStart")
                && p.blockPosition().equals(owner ? home.west().south() : home)));
        ui.action("face_friend", () -> ui.look(Vec3.atCenterOf(owner ? home.west().south() : home).add(0, .8, 0)));
        ui.capture("friend");
        meet("together");
        if (!revisit) {
            moveCharcoal();
            placeAndBreak();
        }
        ui.touch(home.west(), owner ? Direction.EAST : Direction.SOUTH);
        ui.waitFor("verified_empty", () -> chest(0));
        ui.delay(12);
        ui.action("inventory", () -> record("stock"));
        ui.capture("end", () -> chest(0) && ui.game.level.getBlockState(home.south()).isAir());
        ui.close();
        meet("leave");
    }

    private void visit() {
        // 从随机出生处沿空地绕到箱子南面，不传送、不改出生点。道路上避开屋主和三个工作方块。
        var at = ui.player.blockPosition();
        if (at.getY() > home.getY()) {
            walk(home.south(3).offset(at.getX() - home.getX(), 0, 0));
        } else if (at.getZ() <= home.getZ()) {
            int side = at.getX() < home.getX() ? -3 : 3;
            walk(home.offset(side, 0, at.getZ() - home.getZ()));
            walk(home.offset(side, 0, 3));
        } else {
            walk(home.offset(at.getX() - home.getX(), 0, 3));
        }
        walk(home.west().south(3));
        walk(home.west().south());
    }

    private void walk(BlockPos pos) {
        ui.walkTo("walk_to_chest", pos);
        ui.delay(6);
    }

    private void meet(String label) {
        var mine = Path.of("..", label + (owner ? "-a.trial" : "-b.trial"));
        var other = Path.of("..", label + (owner ? "-b.trial" : "-a.trial"));
        ui.action("ready_" + label, () -> {
            try { Files.createFile(mine); }
            catch (java.io.IOException error) { throw new IllegalStateException(label, error); }
        });
        ui.waitFor("wait_" + label, 1500, () -> {
            if (!Files.isRegularFile(other)) return false;
            long start = Math.max(mine.toFile().lastModified(), other.toFile().lastModified());
            return System.currentTimeMillis() >= start + 400;
        });
    }

    private boolean chest(int count) {
        if (!(ui.menu() instanceof ChestMenu menu) || menu.getRowCount() != 3 || !menu.getCarried().isEmpty()) return false;
        for (int slot = 1; slot < 27; slot++) if (!menu.getSlot(slot).getItem().isEmpty()) return false;
        var first = menu.getSlot(0).getItem();
        return count == 0 ? first.isEmpty() : first.is(Items.CHARCOAL) && first.getCount() == count;
    }

    private void moveCharcoal() {
        ui.touch(home.west(), owner ? Direction.EAST : Direction.SOUTH);
        ui.waitFor("two", () -> chest(2) && ui.count(Items.CHARCOAL) == 0);
        ui.capture("two", () -> chest(2) && ui.count(Items.CHARCOAL) == 0);
        meet("take");
        if (!owner) ui.action("take", () -> ui.click(0, 0, ContainerInput.QUICK_MOVE));
        ui.waitFor("empty", () -> chest(0) && ui.count(Items.CHARCOAL) == (owner ? 0 : 2));
        ui.capture("empty", () -> chest(0) && ui.count(Items.CHARCOAL) == (owner ? 0 : 2));
        meet("return");
        if (!owner) {
            int[] source = new int[1];
            ui.action("hold_coal", () -> {
                source[0] = ui.slot(Items.CHARCOAL);
                ui.click(source[0], 0, ContainerInput.PICKUP);
            });
            ui.action("replace", () -> ui.click(0, 1, ContainerInput.PICKUP));
            ui.action("keep_one", () -> ui.click(source[0], 0, ContainerInput.PICKUP));
        }
        ui.waitFor("one", () -> chest(1) && ui.count(Items.CHARCOAL) == (owner ? 0 : 1));
        ui.capture("one", () -> chest(1) && ui.count(Items.CHARCOAL) == (owner ? 0 : 1));
        meet("claim");
        // 两个客户端的游戏刻相位不同。约好在同一时点请求普通点击，由各自的渲染线程执行。
        // 如果一方此时已看到空箱，保留为先后操作样本，不能算作两人争取同一件。
        var result = new java.util.concurrent.CompletableFuture<Boolean>();
        ui.action("arm", () -> {
            long due = Math.max(Path.of("..", "claim-a.trial").toFile().lastModified(),
                    Path.of("..", "claim-b.trial").toFile().lastModified()) + 1200;
            var timer = java.util.concurrent.CompletableFuture.delayedExecutor(
                    Math.max(0, due - System.currentTimeMillis()), java.util.concurrent.TimeUnit.MILLISECONDS);
            var client = ui.game;
            timer.execute(() -> client.execute(() -> {
                if (!chest(1)) {
                    result.complete(false);
                    return;
                }
                mark("click_one");
                ui.click(0, 0, ContainerInput.QUICK_MOVE);
                noteCoal();
                result.complete(true);
            }));
        });
        ui.waitFor("claim", () -> {
            if (!result.isDone()) return false;
            require(result.join(), "the other player was already done");
            return true;
        });
        ui.waitFor("gone_from_box", () -> {
            noteCoal();
            return chest(0);
        });
        int[] samples = {0};
        ui.waitFor("settled", () -> {
            require(chest(0), "chest changed after both clicks");
            noteCoal();
            return ++samples[0] >= 25;
        });
        ui.capture("claimed", () -> chest(0) && ui.count(Items.CHARCOAL) == latestCoal);
        ui.action("before_close", () -> record("closed"));
        ui.close();
        meet("outside");
    }

    private void placeAndBreak() {
        var spot = home.south();
        if (owner) {
            ui.select(Items.OAK_PLANKS);
            ui.touch(spot.below(), Direction.UP);
            ui.waitFor("placed", () -> ui.game.level.getBlockState(spot).is(Blocks.OAK_PLANKS));
        } else {
            ui.action("look_plank", () -> ui.look(Vec3.atCenterOf(spot)));
            ui.waitFor("saw", () -> ui.game.level.getBlockState(spot).is(Blocks.OAK_PLANKS));
        }
        ui.capture("plank", () -> ui.game.level.getBlockState(spot).is(Blocks.OAK_PLANKS));
        meet("break");
        if (!owner) ui.mine("broke", spot, Blocks.OAK_PLANKS);
        ui.waitFor("gone", () -> ui.game.level.getBlockState(spot).isAir());
        ui.delay(40);
        ui.capture("removed", () -> ui.game.level.getBlockState(spot).isAir());
        meet("removed");
        if (!owner) {
            ui.waitFor("collect", () -> {
                for (var entity : ui.game.level.entitiesForRendering()) {
                    if (entity instanceof ItemEntity item && !item.isRemoved() && item.getItem().is(Items.OAK_PLANKS)
                            && item.distanceToSqr(ui.player) < 64) {
                        Vec3 target = item.position();
                        ui.look(new Vec3(target.x, ui.player.getEyeY(), target.z));
                        ui.game.options.keyUp.setDown(ui.player.position().subtract(target).horizontalDistance() > .3);
                        return false;
                    }
                }
                ui.game.options.keyUp.setDown(false);
                return true;
            });
            ui.delay(6);
            walk(home.west().south());
        }
        meet("picked_up");
    }

    private void noteCoal() {
        int coal = ui.count(Items.CHARCOAL);
        if (coal != latestCoal) {
            mark("visible_coal " + coal);
            latestCoal = coal;
        }
    }

    private void record(String kind) {
        require(chest(0) && ui.game.level.getBlockState(home.south()).isAir(), "chest or plank changed");
        require(ui.player.getOffhandItem().isEmpty(), "item in off hand");
        for (var entity : ui.game.level.entitiesForRendering()) {
            if (entity instanceof ItemEntity item && !item.isRemoved() && item.distanceToSqr(ui.player) < 64) {
                require(!item.getItem().is(Items.OAK_PLANKS) && !item.getItem().is(Items.CHARCOAL), "uncollected item");
            }
        }
        var slots = new TreeMap<Integer, String>();
        for (int i = 0; i < 36; i++) {
            var stack = ui.player.getInventory().getItem(i);
            if (!stack.isEmpty()) {
                require(stack.is(Items.CHARCOAL) || stack.is(Items.OAK_PLANKS) || stack.is(Items.STICK)
                        || stack.is(Items.WOODEN_PICKAXE), "unexpected item");
                slots.put(i, stack.getItem() + " " + stack.getCount() + " " + stack.getDamageValue());
            }
        }
        require(ui.count(Items.STICK) == (owner ? 2 : 0) && ui.count(Items.WOODEN_PICKAXE) == (owner ? 1 : 0),
                "tools changed");
        mark(kind + " " + new Gson().toJson(Map.of("coal", ui.count(Items.CHARCOAL),
                "plank", ui.count(Items.OAK_PLANKS), "slots", slots)));
    }
}
