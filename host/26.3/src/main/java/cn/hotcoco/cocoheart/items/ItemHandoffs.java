package cn.hotcoco.cocoheart.items;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.ItemStackWithSlot;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.ContainerEntity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/** 将同一次物品转移涉及的存档关联。采集只在负责该操作的地区中执行。 */
public final class ItemHandoffs {
    static final String STAMP = "cocoheart:items_revision";
    public static final String TRADE_RECEIPTS = "cocoheart:trade_receipts";
    static final String CURSOR = "cocoheart:cursor";
    private final SaveGroups<CompoundTag> groups;

    /** 供启动入口区分恢复拒绝与正常结束，不在存档线程里退出进程。 */
    public static final class StartupFailure extends IllegalStateException {
        private StartupFailure(IllegalStateException failure) {
            super(failure.getMessage(), failure);
        }
    }

    public ItemHandoffs(LevelStorageSource.LevelStorageAccess storage) {
        var recovery = new ItemRecovery(storage);
        try {
            recovery.recover();
        } catch (IllegalStateException failure) {
            throw new StartupFailure(failure);
        }
        groups = new SaveGroups<>(recovery.journal(), ItemHandoffs::combine);
    }

    // 一个区块有多个容器，后一次搬运不能把另一只箱子尚未落盘的结果挤掉。
    static CompoundTag combine(CompoundTag earlier, CompoundTag later) {
        if (later.contains("Player")) {
            if (earlier.contains("CargoRider") && !later.contains("CargoRider")) {
                var dismounted = copyEntries(later);
                dismounted.putBoolean("CargoRider", false);
                return dismounted;
            }
            return later;
        }
        // 两代记录可能同时等待写盘。保留各自独立的目录，未修改的内容只读共享。
        var result = copyEntries(earlier);
        var edits = copyEntries(earlier.getCompound("Edits").orElseThrow());
        result.put("Edits", edits);
        var additions = later.getCompound("Edits").orElseThrow();
        for (String key : additions.keySet()) {
            var old = edits.getCompound(key).orElse(null);
            var next = additions.getCompound(key).orElseThrow();
            // 车船已换区又被打开，新货物不能抹掉重建这个实体所需的位置和身份。
            if (old != null && old.contains("CargoSnapshot") && !next.contains("CargoMove")) {
                // 只有这个分支会写入旧记录的内部，必须先分离车船和它的快照。
                var cargo = copyEntries(old);
                var snapshot = copyEntries(old.getCompound("CargoSnapshot").orElseThrow());
                if (next.contains("Items")) snapshot.put("Items", next.get("Items"));
                else snapshot.remove("Items");
                cargo.put("CargoSnapshot", snapshot);
                edits.put(key, cargo);
            } else {
                edits.put(key, next);
            }
        }
        return result;
    }

    // 只适用于已脱离游戏对象、提交后不再改写的交接数据。不能拿来复制仍在使用的背包。
    private static CompoundTag copyEntries(CompoundTag source) {
        var result = new CompoundTag();
        source.forEach(result::put);
        return result;
    }

    private static boolean storedPlayer(ServerPlayer user) {
        return user.isRealPlayer && user.getBukkitEntity().isPersistent()
                && !org.spigotmc.SpigotConfig.disablePlayerDataSaving && !user.level().noSave();
    }

    /** 领取进度和背包必须进入同一代交接记录。 */
    public static void trade(ServerPlayer player) {
        if (!storedPlayer(player)) throw new IllegalStateException("Trade delivery requires a persistent player and world");
        var change = new Change(player.level());
        change.player(player);
        change.commit();
    }

    /** 这些方块不经过菜单。只观察实际使用的方块，事件取消、空操作都不会产生记录。 */
    public static final class DirectUse {
        private final List<? extends Container> parts;
        private final ItemStack[][] previous;

        private DirectUse(List<? extends Container> parts) {
            this.parts = parts;
            this.previous = new ItemStack[parts.size()][];
            for (int index = 0; index < parts.size(); index++) {
                var storage = parts.get(index);
                var image = new ItemStack[storage.getContainerSize()];
                for (int i = 0; i < image.length; i++) image[i] = storage.getItem(i).copy();
                previous[index] = image;
            }
        }

        public void finish(ServerPlayer player) {
            if (!storedPlayer(player)) return;
            var change = new Change(player.level());
            // 一次热键交换可能横跨两个区块，必须在同一份交接里结算全部变化。
            for (int i = 0; i < parts.size(); i++) change.changedSide(parts.get(i), previous[i], 0);
            if (change.updates.isEmpty()) return;
            change.player(player);
            change.commit();
        }
    }

    public static DirectUse beforeShelves(ServerPlayer player,
            List<net.minecraft.world.level.block.entity.ShelfBlockEntity> parts) {
        return storedPlayer(player) ? new DirectUse(List.copyOf(parts)) : null;
    }

    public static DirectUse beforeUse(net.minecraft.world.level.Level level, BlockPos pos, BlockState state, ServerPlayer player) {
        if (!(state.getBlock() instanceof net.minecraft.world.level.block.DecoratedPotBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.ChiseledBookShelfBlock
                || state.getBlock() instanceof net.minecraft.world.level.block.JukeboxBlock)) return null;
        if (!storedPlayer(player) || player.level() != level) return null;
        return level.getBlockEntity(pos) instanceof Container storage ? new DirectUse(List.of(storage)) : null;
    }

    // 只比较真实容器的格子。菜单上半部分有变化才登记，不把整理背包当成从仓库取物。
    public static ItemStack[] beforeClick(AbstractContainerMenu menu, Player player) {
        if (menu.slots.isEmpty() || !(player instanceof ServerPlayer user) || !storedPlayer(user)) return null;
        var storage = menu.slots.getFirst().container;
        if (!(storage instanceof BlockEntity || storage instanceof CompoundContainer
                || storage instanceof ContainerEntity)) return null;
        var previous = new ItemStack[storage.getContainerSize()];
        for (int i = 0; i < previous.length; ++i) previous[i] = storage.getItem(i).copy();
        return previous;
    }

    public static void menu(AbstractContainerMenu menu, Player player, ItemStack[] previous) {
        if (previous == null || !(player instanceof ServerPlayer user) || !storedPlayer(user)) return;
        var storage = menu.slots.getFirst().container;
        var change = new Change(user.level());
        if (storage instanceof CompoundContainer both) {
            change.changedSide(both.container1, previous, 0);
            change.changedSide(both.container2, previous, both.container1.getContainerSize());
            if (!change.updates.isEmpty()
                    && both.container1 instanceof net.minecraft.world.level.block.entity.ChestBlockEntity first
                    && both.container2 instanceof net.minecraft.world.level.block.entity.ChestBlockEntity second) {
                change.ensurePair(first, second);
                change.ensurePair(second, first);
            }
        } else {
            change.changedSide(storage, previous, 0);
        }
        if (!change.updates.isEmpty()) {
            change.player(user);
            change.commit();
        }
    }

    // 不读任何格子，先验证两端的每一半都在同一份区块存档里。车船另存，不能走这里。
    private static boolean inChunk(Container container, BlockEntity anchor) {
        if (container instanceof CompoundContainer both) {
            return inChunk(both.container1, anchor) && inChunk(both.container2, anchor);
        }
        return container instanceof BlockEntity block && block.getLevel() == anchor.getLevel()
                && ChunkPos.pack(block.getBlockPos()) == ChunkPos.pack(anchor.getBlockPos());
    }

    // 相同区块中的搬运也可能接续一次尚未确认的背包交接。没有涉及的容器不读取格子。
    private static boolean pending(ServerLevel world, Container container) {
        if (container instanceof CompoundContainer both) {
            return pending(world, both.container1) || pending(world, both.container2);
        }
        if (!(container instanceof BlockEntity block) || block.getLevel() != world) return false;
        var pos = block.getBlockPos();
        var groups = world.getServer().cocoheart$items.groups;
        String address = key(world, false, pos.getX() >> 4, pos.getZ() >> 4);
        return groups.participates(address) && groups.outstanding(address,
                data -> data.getCompound("Edits").orElseThrow().contains(Long.toString(pos.asLong())));
    }

    public static void hopper(Container source, Container target) {
        boolean local = source instanceof BlockEntity a && inChunk(target, a)
                || target instanceof BlockEntity b && inChunk(source, b);
        ServerLevel world = source instanceof Entity e ? (ServerLevel) e.level()
                : target instanceof Entity e ? (ServerLevel) e.level()
                : source instanceof BlockEntity block ? (ServerLevel) block.getLevel()
                : target instanceof BlockEntity block ? (ServerLevel) block.getLevel() : null;
        if (world == null || world.noSave()) return;
        if (local && !pending(world, source) && !pending(world, target)) return;
        var change = new Change(world);
        change.container(source);
        change.container(target);
        // 两辆车共用同一实体区块键。即使先前没有交接，下一次取货也可能只先保存玩家。
        // 必须连同交出物品的那辆车一起保留，不能让重开时旧车上的货物再次出现。
        if (local || change.updates.size() > 1
                || source instanceof ContainerEntity && target instanceof ContainerEntity) change.commit();
    }

    /** 已断电的机器不能用出货瞬间的通电状态恢复。只续记尚在等待落盘的这一台。 */
    public static void released(net.minecraft.world.level.Level world, BlockPos pos) {
        if (!(world instanceof ServerLevel level) || level.noSave()) return;
        var groups = level.getServer().cocoheart$items.groups;
        String address = key(level, false, pos.getX() >> 4, pos.getZ() >> 4);
        if (!groups.participates(address) || !groups.outstanding(address,
                data -> data.getCompound("Edits").orElseThrow().contains(Long.toString(pos.asLong())))) return;
        var chunk = level.getChunkIfLoaded(pos);
        if (chunk == null || !(chunk.getBlockEntity(pos) instanceof Container machine)) return;
        var change = new Change(level);
        change.container(machine);
        change.commit();
    }

    /** 合成器先送出成品和配方余料，最后才扣原料。只在这次合成结束时一起登记。 */
    public static final class CraftOutputs {
        private final java.util.Set<Container> destinations = new java.util.LinkedHashSet<>();
        private final java.util.List<ItemEntity> drops = new java.util.ArrayList<>();

        public void received(Container target) {
            destinations.add(target);
        }

        public void ejected(ItemEntity item) {
            if (item != null) drops.add(item);
        }

        public void complete(net.minecraft.world.level.block.entity.CrafterBlockEntity machine) {
            if (!(machine.getLevel() instanceof ServerLevel level) || level.noSave() || machine.isRemoved()) return;
            boolean local = drops.isEmpty() && destinations.stream().allMatch(target -> inChunk(target, machine));
            if (local && !pending(level, machine) && destinations.stream().noneMatch(target -> pending(level, target))) return;
            var change = new Change(level);
            change.container(machine);
            if (change.updates.isEmpty()) return;
            for (var target : destinations) change.container(target);
            for (var item : drops) change.spawned(item);
            if (local || change.updates.size() > 1) change.commit();
        }
    }

    // 投掷器、唱片机弹出物品后，原容器和地面物品会分开保存。
    public static void ejected(Container machine, ItemEntity item) {
        if (!(machine instanceof BlockEntity block) || !(block.getLevel() instanceof ServerLevel level) || level.noSave() || block.isRemoved()) return;
        var change = new Change(level);
        change.container(machine);
        if (change.updates.isEmpty()) return;
        change.spawned(item);
        if (change.updates.size() > 1) change.commit();
    }

    /** 放书和按按钮取书都不走普通点击。背包已满时，书还会成为独立保存的地面物品。 */
    public static void lectern(Container storage, Player actor, ItemEntity dropped) {
        if (!(actor instanceof ServerPlayer player) || !storedPlayer(player)
                || !(storage instanceof LecternBlockEntity.LecternInventory books) || !books.getLectern().real) return;
        var change = new Change(player.level());
        change.container(books);
        if (change.updates.isEmpty()) return;
        change.player(player);
        if (dropped != null && dropped.level() == player.level() && !dropped.isRemoved() && !dropped.getItem().isEmpty()) {
            dropped.cocoheart$tracked = true;
            change.drop(dropped);
        }
        change.commit();
    }

    /** 方块、地面物品和可能已经变动的背包会分别保存，必须在掉落事件结束后一起登记。 */
    public static void broken(ServerLevel level, ServerPlayer player, BlockPos pos, BlockState previous,
                              List<ItemEntity> drops) {
        if (level.noSave()) return;
        var chunk = level.getChunkIfLoaded(pos);
        if (chunk == null) return;
        var after = chunk.getBlockState(pos);
        var change = new Change(level);
        if (after.isAir() || after.is(net.minecraft.world.level.block.Blocks.WATER)) {
            var removal = new CompoundTag();
            removal.putInt("x", pos.getX());
            removal.putInt("y", pos.getY());
            removal.putInt("z", pos.getZ());
            removal.putBoolean("CocoHeartRemoved", true);
            removal.store("CocoHeartState", BlockState.CODEC, after);
            change.block(pos, removal);
        } else if (chunk.getBlockEntity(pos) instanceof Container replacement) {
            // 插件在掉落事件中放回了容器。绝不能用先前的空位覆盖新内容。
            change.container(replacement);
        } else return;
        if (previous.getBlock() instanceof net.minecraft.world.level.block.ChestBlock
                && previous.getValue(net.minecraft.world.level.block.ChestBlock.TYPE)
                != net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
            BlockPos other = pos.relative(net.minecraft.world.level.block.ChestBlock.getConnectedDirection(previous));
            var neighbor = level.getChunkIfLoaded(other);
            if (neighbor != null && neighbor.getBlockEntity(other) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity half) {
                change.container(half);
                neighbor.markUnsaved();
            }
        }
        if (player.level() == level && storedPlayer(player)) change.player(player);
        for (var item : drops) change.spawned(item);
        change.commit();
    }

    /** 包括快捷丢弃、关窗和配方溢出。只登记实际生成、未被插件取消的物品。 */
    public static void thrown(ServerPlayer player, ItemEntity item) {
        if (!storedPlayer(player) || player.level() != item.level()) return;
        var change = new Change(player.level());
        item.cocoheart$tracked = true;
        change.player(player);
        change.drop(item);
        change.commit();
    }

    public static void death(ServerPlayer player, List<ItemEntity> drops) {
        if (drops.isEmpty() || !storedPlayer(player)) return;
        var change = new Change(player.level());
        change.player(player);
        for (var item : drops) {
            item.cocoheart$tracked = true;
            change.drop(item);
        }
        change.commit();
    }

    // 只让尚未确认的交接延续到下一段水道。完成后不向普通物品堆传播追踪状态。
    private static boolean tracked(ItemEntity item, ServerLevel level, int x, int z) {
        if (!item.cocoheart$tracked) return false;
        item.cocoheart$tracked = level.getServer().cocoheart$items.groups.outstanding(key(level, true, x, z),
                image -> image.getCompound("Edits").orElseThrow().getCompound(item.getStringUUID())
                        .map(tag -> tag.getBooleanOr("CocoHeartDrop", false)).orElse(false));
        return item.cocoheart$tracked;
    }

    public static void mergedDrops(ItemEntity from, ItemEntity to) {
        if (!(to.level() instanceof ServerLevel level) || from.level() != level) return;
        boolean fromPending = tracked(from, level, from.chunkPosition().x(), from.chunkPosition().z());
        boolean toPending = tracked(to, level, to.chunkPosition().x(), to.chunkPosition().z());
        if (!fromPending && !toPending && from.cocoheart$storedAt == null && to.cocoheart$storedAt == null) return;
        to.cocoheart$tracked = fromPending || toPending;
        var change = new Change(level);
        change.drop(from);
        change.drop(to);
        change.commit();
    }

    public static void pickup(ItemEntity item, Container receiver) {
        if (!(item.level() instanceof ServerLevel level)) return;
        var change = new Change(level);
        if (receiver instanceof net.minecraft.world.entity.player.Inventory inventory
                && inventory.player instanceof ServerPlayer player) {
            if (!storedPlayer(player)) return;
            change.player(player);
        } else {
            change.container(receiver);
        }
        if (!change.updates.isEmpty()) {
            change.drop(item);
            change.commit();
        }
    }

    public static void saveCursor(Player player, ValueOutput out) {
        if (player instanceof ServerPlayer && player.containerMenu != null) {
            var cursor = player.containerMenu.getCarried();
            if (!cursor.isEmpty()) out.store(CURSOR, ItemStack.CODEC, cursor);
        }
    }

    public static void restoreCursor(Player player, ValueInput in) {
        if (player instanceof ServerPlayer) {
            in.read(CURSOR, ItemStack.CODEC).ifPresent(stack -> {
                int slot = player.getInventory().getFreeSlot();
                if (slot >= 0) player.getInventory().setItem(slot, stack);
                else player.inventoryMenu.setCarried(stack);
            });
        }
    }

    private static String key(ServerLevel level, boolean entities, int x, int z) {
        return (entities ? "e/" : "b/") + level.dimension().identifier() + "/" + x + "/" + z;
    }

    private String prepare(String key) {
        try {
            return groups.prepare(key, ItemHandoffs::readyToConfirm);
        } catch (IOException e) {
            throw new UncheckedIOException("CocoHeart: cannot checkpoint item transfers for " + key, e);
        }
    }

    private static boolean readyToConfirm(CompoundTag record) {
        if (!record.getBooleanOr("Entities", false)) return true;
        var edits = record.getCompound("Edits").orElseThrow();
        for (String id : edits.keySet()) {
            var edit = edits.getCompound(id).orElseThrow();
            if (edit.getBooleanOr("DropTransit", false) || "departing".equals(edit.getStringOr("CargoMove", ""))) {
                return false;
            }
        }
        return true;
    }

    public static ChunkPos departing(Entity.EntityTreeNode node) {
        var entity = node.root;
        if (entity instanceof ItemEntity item && !item.isRemoved() && !item.getItem().isEmpty()
                && item.level() instanceof ServerLevel level && !level.noSave()) {
            var change = new Change(level);
            change.drop(item, true);
            change.commit();
            return item.chunkPosition();
        }
        // 动物乘船时只在拆开乘坐关系之前采一次整船。拆开后不能拿空座覆盖它，驾驶者仍归玩家档。
        if (node.parent != null || entity.isPassenger() || (node.passengers != null && node.passengers.length != 0)
                || !(entity.level() instanceof ServerLevel origin)) return null;
        if (!(entity instanceof ContainerEntity) && !pendingRider(entity, origin, entity.chunkPosition())) return null;
        if (entity.moonrise$hasAnyPlayerPassengers()) return null;
        var change = new Change(origin);
        var pos = entity.chunkPosition();
        if (!change.cargo(entity, origin, pos, "departing", origin, pos)) return null;
        change.commit();
        return pos;
    }

    public static void arrived(Entity entity, ServerLevel origin, ChunkPos from, long flags) {
        if (from != null && entity instanceof ItemEntity item && (entity.isRemoved() || entity.level().noSave())) {
            // 目标无可保存实体，不能让出发区块一直等待交接结束。
            var change = new Change(origin);
            change.removedDrop(item, origin, from.x(), from.z());
            change.commit();
            item.cocoheart$storedAt = null;
            return;
        }
        if (entity.isRemoved()) return;
        if (entity instanceof ServerPlayer player && origin != player.level()
                && (flags & ServerPlayer.TELEPORT_FLAGS_PLAYER_RESPAWN) == 0
                && player.getBukkitEntity().isPersistent()) {
            // 必须等目的地已接手、乘客关系恢复之后再存。取消或失败的传送不会到这里。
            player.level().getServer().getPlayerList().playerIo.cocoheart$arrived(player);
        } else if (from != null && entity instanceof ItemEntity item) {
            var destination = (ServerLevel) item.level();
            var change = new Change(destination);
            item.cocoheart$tracked = true;
            item.cocoheart$storedAt = null; // 旧世界的位置由本次出发记录负责
            if (origin != destination || !from.equals(item.chunkPosition())) {
                change.removedDrop(item, origin, from.x(), from.z());
            }
            change.drop(item);
            change.commit();
        } else if (from != null) {
            moveCargo(entity, origin, from);
        }
    }

    // 先下船再只保存船的终点时，原区块的旧船仍带着这个乘客。两份状态要一起复原。
    private static void mobSeat(Entity vehicle, Entity passenger, boolean mounted) {
        if (!(vehicle instanceof ContainerEntity) || !(passenger instanceof net.minecraft.world.entity.Mob)
                || !vehicle.persist || !passenger.persist || !passenger.valid || !vehicle.valid
                || vehicle.isPassenger() || vehicle.isRemoved() || passenger.isRemoved()
                || vehicle.level() != passenger.level() || !(vehicle.level() instanceof ServerLevel level)
                || level.noSave() || vehicle.moonrise$hasAnyPlayerPassengers() || passenger.moonrise$hasAnyPlayerPassengers()) return;
        var change = new Change(level);
        if (!change.cargo(vehicle, level, vehicle.chunkPosition(), "arrived", level, passenger.chunkPosition())) return;
        if (!mounted && !change.cargo(passenger, level, passenger.chunkPosition(), "arrived")) return;
        change.commit();
        passenger.cocoheart$pendingCargoRider = !mounted;
    }

    private static boolean pendingRider(Entity entity, ServerLevel level, ChunkPos pos) {
        if (!entity.cocoheart$pendingCargoRider) return false;
        entity.cocoheart$pendingCargoRider = level.getServer().cocoheart$items.groups.outstanding(
                key(level, true, pos.x(), pos.z()), image -> image.getCompound("Edits").orElseThrow()
                        .getCompound(entity.getStringUUID()).map(tag -> tag.contains("CargoSnapshot")).orElse(false));
        return entity.cocoheart$pendingCargoRider;
    }

    /** 载货船有人驾驶时由玩家档保管。上下船才交接，不在每次跨线时复制整船。 */
    public static void riderChanged(Entity vehicle, Entity passenger, boolean mounted) {
        if (!(passenger instanceof ServerPlayer rider)) {
            mobSeat(vehicle, passenger, mounted);
            return;
        }
        if (!(vehicle instanceof ContainerEntity) || !vehicle.persist || vehicle.isRemoved() || rider.isRemoved() || !storedPlayer(rider)
                || rider.connection == null || rider.connection.isDisconnected() || rider.hasDisconnected()
                || vehicle.level() != rider.level() || vehicle.isPassenger()) return;
        var level = rider.level();
        var change = new Change(level);
        change.player(rider);
        if (!mounted) {
            change.updates.get("p/" + rider.getStringUUID()).putBoolean("CargoRider", false);
            ServerPlayer staying = soleRider(vehicle);
            if (staying != null) {
                change.player(staying);
                change.cargo(vehicle, level, vehicle.chunkPosition(), "removed");
            } else if (vehicle.moonrise$hasAnyPlayerPassengers()
                    || !change.cargo(vehicle, level, vehicle.chunkPosition(), "arrived")) return;
        } else {
            change.cargo(vehicle, level, vehicle.chunkPosition(), "removed");
        }
        change.commit();
    }

    private static ServerPlayer soleRider(Entity vehicle) {
        if (!vehicle.hasExactlyOnePlayerPassenger()) return null;
        for (Entity passenger : vehicle.getIndirectPassengers()) {
            if (passenger instanceof ServerPlayer user && user.getVehicle() == vehicle && storedPlayer(user)) return user;
        }
        return null;
    }

    public static void crossedChunk(Entity entity, int oldX, int oldZ) {
        if (entity instanceof ItemEntity item && !item.isRemoved() && item.level() instanceof ServerLevel level) {
            if (level.noSave() || item.getItem().isEmpty()) return;
            // 等到拾取才补记时，原区块可能早已写空并卸载。必须趁两端仍归这里处理时配对。
            // 从未存过、也没参加交接的普通掉落物不需要登记。
            var saved = item.cocoheart$storedAt;
            boolean leavingSaved = saved != null && saved.x() == oldX && saved.z() == oldZ;
            if (!leavingSaved && !tracked(item, level, oldX, oldZ)) return;
            var change = new Change(level);
            if (!leavingSaved) change.removedDrop(item, level, oldX, oldZ);
            change.drop(item); // 同时登记旧位置的移除，后续拾取只更新此刻的新位置
            change.commit();
            item.cocoheart$tracked = item.cocoheart$storedAt != null;
            return;
        }
        if ((entity instanceof ContainerEntity || entity.cocoheart$pendingCargoRider)
                && !entity.isPassenger() && !entity.moonrise$hasAnyPlayerPassengers()
                && !entity.isRemoved() && entity.level() instanceof ServerLevel level) {
            var before = new ChunkPos(oldX, oldZ);
            if (entity instanceof ContainerEntity || pendingRider(entity, level, before)) moveCargo(entity, level, before);
        }
    }

    private static void moveCargo(Entity entity, ServerLevel origin, ChunkPos from) {
        var destination = (ServerLevel) entity.level();
        var change = new Change(destination);
        if (!change.cargo(entity, destination, entity.chunkPosition(), "arrived", origin, from)) return;
        if (origin != destination || !from.equals(entity.chunkPosition())) {
            change.cargo(entity, origin, from, "removed");
        }
        change.commit();
        if (!(entity instanceof ContainerEntity)) entity.cocoheart$pendingCargoRider = true;
    }

    /** 下船后的动物仍可能在当前区块内走动。旧快照不能把已写入的新位置拉回船边。 */
    public static void savingRider(Entity rider) {
        if (!(rider.level() instanceof ServerLevel level) || level.noSave() || rider.isRemoved()
                || !rider.shouldBeSaved() || !pendingRider(rider, level, rider.chunkPosition())) return;
        var change = new Change(level);
        if (change.cargo(rider, level, rider.chunkPosition(), "arrived")) change.commit();
    }

    /** 首次正常保存记住落点，后续的跨区块交接在离开时登记。这里也处理未经过常规移动的保存。 */
    public static void savingDrop(ItemEntity item) {
        if (!(item.level() instanceof ServerLevel level) || level.noSave() || item.getItem().isEmpty()) return;
        if (item.cocoheart$storedAt == null) {
            item.cocoheart$storedAt = item.chunkPosition();
        } else if (!item.cocoheart$storedAt.equals(item.chunkPosition())) {
            var change = new Change(level);
            change.drop(item);
            change.commit();
        }
    }

    public static void destroyed(Entity entity) {
        if (!(entity.level() instanceof ServerLevel level)) return;
        if (entity instanceof ItemEntity item && ((item.cocoheart$storedAt != null && !item.cocoheart$storedAt.equals(item.chunkPosition()))
                || tracked(item, level, item.chunkPosition().x(), item.chunkPosition().z()))) {
            var gone = new Change(level);
            gone.retireOrigin(item);
            gone.removedDrop(item, level, item.chunkPosition().x(), item.chunkPosition().z());
            item.cocoheart$storedAt = null;
            gone.commit();
            return;
        }
        if (!(entity instanceof ContainerEntity) && !pendingRider(entity, level, entity.chunkPosition())) return;
        var change = new Change(level);
        // 销毁通知早于乘客脱离，不能等待已被移除的车船再发一次下车通知。
        var rider = soleRider(entity);
        if (rider != null && storedPlayer(rider) && rider.level() == level) {
            change.player(rider);
            var state = change.updates.get("p/" + rider.getStringUUID());
            state.putBoolean("CargoRider", false);
            state.remove("RootVehicle");
        }
        change.cargo(entity, level, entity.chunkPosition(), "removed");
        change.commit();
    }

    /** 卸载前只判断是否有待确认的方块交接，不在区块调度锁内触发写盘。 */
    public boolean pendingBlock(ServerLevel level, int x, int z) {
        String address = key(level, false, x, z);
        return groups.participates(address) && groups.hasPending(address);
    }

    public AutomaticSave prepareAutomatic(ServerLevel level, int x, int z) {
        var blocks = key(level, false, x, z);
        var entities = key(level, true, x, z);
        if (!groups.participates(blocks) && !groups.participates(entities)) return null;
        return new AutomaticSave(groups, groups.ticket(blocks, ItemHandoffs::readyToConfirm),
                groups.ticket(entities, ItemHandoffs::readyToConfirm));
    }

    private String chunkReceipt(String address) {
        String confirmed = groups.confirmedVersion(address);
        return confirmed != null ? confirmed : prepare(address);
    }

    public static String beforeChunk(ServerLevel level, int x, int z) {
        return level.getServer().cocoheart$items.chunkReceipt(key(level, false, x, z));
    }

    public static CompoundTag beforeEntities(ServerLevel level, int x, int z, CompoundTag tag) {
        String version = level.getServer().cocoheart$items.chunkReceipt(key(level, true, x, z));
        return stampEntities(x, z, tag, version);
    }

    static CompoundTag stampEntities(int x, int z, CompoundTag tag, String version) {
        if (version == null) return tag;
        // 最后一份掉落物被捡走时，也需要能证明这次空存档确实已经写完。
        if (tag == null) {
            tag = NbtUtils.addCurrentDataVersion(new CompoundTag());
            tag.store("Position", ChunkPos.CODEC, new ChunkPos(x, z));
            tag.put("Entities", new ListTag());
        }
        tag.putString(STAMP, version);
        return tag;
    }

    // 边缘区块只有临时加入的实体。把已离开的身份从合并后的旧档移除，再允许确认版本。
    public record TransientSave(CompoundTag tag, CompoundTag edits) {}

    public TransientSave transientSave(ServerLevel level, int x, int z, CompoundTag save) {
        var address = key(level, true, x, z);
        String version = groups.confirmedVersion(address);
        if (version != null) return new TransientSave(stampEntities(x, z, save, version), null);
        // 在同一次受保护的版本读取中保留对应的不可变快照，不在磁盘合并时回头查新版本。
        var selected = new java.util.concurrent.atomic.AtomicReference<CompoundTag>();
        try {
            version = groups.prepare(address, image -> {
                if (!readyToConfirm(image)) return false;
                selected.set(image.getCompound("Edits").orElseThrow());
                return true;
            });
        } catch (IOException failure) {
            throw new UncheckedIOException("CocoHeart: transient save failed for " + address, failure);
        }
        return new TransientSave(stampEntities(x, z, save, version), selected.get());
    }

    public static void reconcileTransient(CompoundTag save, CompoundTag edits) {
        if (edits == null) return;
        var entities = save.getList("Entities").orElseThrow();
        var seen = new java.util.HashSet<String>();
        // 刚加入区块的实体排在后面。同一身份只保留最新一次，并尊重交接中的移除。
        for (int i = entities.size() - 1; i >= 0; --i) {
            var entity = entities.getCompound(i).orElseThrow();
            var uuid = entity.read("UUID", net.minecraft.core.UUIDUtil.CODEC);
            if (uuid.isEmpty()) continue;
            String id = uuid.get().toString();
            var change = edits.getCompound(id).orElse(null);
            if (change == null) continue;
            if (!seen.add(id) || "removed".equals(change.getStringOr("CargoMove", ""))
                    || !change.getBooleanOr("CocoHeartDrop", true)) entities.remove(i);
        }
    }

    public static void completeChunk(ServerLevel level, int x, int z, boolean entities, CompoundTag tag) {
        if (tag == null) return;
        String version = tag.getStringOr(STAMP, "");
        if (!version.isEmpty()) level.getServer().cocoheart$items.groups.acknowledge(key(level, entities, x, z), version);
    }

    // 采集背包时同时记住所属版本。等待期间即使又交接了一次，也不能把新凭据贴到旧背包上。
    public PlayerCheckpoint playerCheckpoint(String id) {
        var key = "p/" + id;
        return new PlayerCheckpoint(key, groups.pendingVersion(key));
    }

    public final class PlayerCheckpoint {
        private final String key;
        private final String expected;

        private PlayerCheckpoint(String key, String expected) {
            this.key = key;
            this.expected = expected;
        }

        public boolean prepare(CompoundTag data) {
            if (expected == null && carryReceipt(key, data)) return true;
            if (!java.util.Objects.equals(expected, groups.pendingVersion(key))) return false;
            var actual = ItemHandoffs.this.prepare(key);
            if (!java.util.Objects.equals(expected, actual)) return false;
            if (actual != null) data.putString(STAMP, actual);
            return true;
        }

        public void written() {
            if (expected != null) groups.acknowledge(key, expected);
        }
    }

    // 背包上次已确认且没有新交接时，不需要为了清空一条旧记录再等一次共享写盘。
    // 新玩家档保留该标记。此时中断，恢复仍能识别已写完的一侧，不会覆盖玩家的新进度。
    private boolean carryReceipt(String key, CompoundTag data) {
        String version = groups.confirmedVersion(key);
        if (version == null) return false;
        data.putString(STAMP, version);
        return true;
    }

    public static void beforePlayer(Player player, CompoundTag data) {
        if (!(player instanceof ServerPlayer user)) return;
        String key = "p/" + user.getStringUUID();
        var transfers = user.level().getServer().cocoheart$items;
        if (transfers.carryReceipt(key, data)) return;
        String version = transfers.prepare(key);
        if (version != null) data.putString(STAMP, version);
    }

    public static void completePlayer(Player player, CompoundTag data) {
        if (!(player instanceof ServerPlayer user)) return;
        user.cocoheart$hasPlayerFile = true;
        String version = data.getStringOr(STAMP, "");
        if (!version.isEmpty()) user.level().getServer().cocoheart$items.groups
                .acknowledge("p/" + user.getStringUUID(), version);
    }

    public void finish() {
        try {
            groups.finish();
        } catch (IOException ex) {
            throw new UncheckedIOException("CocoHeart: item recovery file could not be finalized", ex);
        }
    }

    private static final class Change {
        private final ServerLevel level;
        private final Map<String, CompoundTag> updates = new HashMap<>();
        private Map<ServerPlayer, CompoundTag> stagedTrades;
        private final ProblemReporter.Collector problems = new ProblemReporter.Collector();

        Change(ServerLevel level) {
            this.level = level;
        }

        void player(ServerPlayer player) {
            TagValueOutput out = TagValueOutput.createWithContext(problems, player.registryAccess());
            player.getInventory().save(out.list("Inventory", ItemStackWithSlot.CODEC));
            player.getEnderChestInventory().storeAsSlots(out.list("EnderItems", ItemStackWithSlot.CODEC));
            out.store("equipment", EntityEquipment.CODEC, player.getInventory().equipment);
            saveCursor(player, out);
            CompoundTag data = out.buildResult();
            data.putString("Player", player.getStringUUID());
            if (player.cocoheart$tradeState != null) {
                var staged = TradeGuard.next(player.cocoheart$tradeState);
                if (stagedTrades == null) stagedTrades = new java.util.IdentityHashMap<>();
                stagedTrades.put(player, staged);
                data.put(TradeState.KEY, staged.copy());
            }
            if (!player.cocoheart$hasPlayerFile) {
                var folder = level.getServer().getPlayerList().playerIo.getPlayerDir().toPath();
                var path = folder.resolve(player.getStringUUID() + ".dat");
                player.cocoheart$hasPlayerFile = Files.isRegularFile(path);
                if (Files.notExists(path) && Files.notExists(folder.resolve(player.getStringUUID() + ".dat_old"))) {
                    // 首次上线的玩家还没有档案。只在确实没有新旧两代文件时允许建立。
                    var initial = TagValueOutput.createWithContext(problems, player.registryAccess());
                    player.saveWithoutId(initial);
                    data.put("Initial", initial.buildResult());
                }
            }
            if (player.getVehicle() instanceof ContainerEntity && player.getRootVehicle() == player.getVehicle()
                    && player.getVehicle().hasExactlyOnePlayerPassenger()
                    && player.getVehicle().persist && !player.getVehicle().isRemoved()) {
                var mounted = TagValueOutput.createWithContext(problems, player.registryAccess());
                player.saveWithoutId(mounted);
                var saved = mounted.buildResult();
                if (saved.contains("RootVehicle")) {
                    data.putBoolean("CargoRider", true);
                    for (String key : List.of("RootVehicle", "Pos", "Dimension")) {
                        if (saved.contains(key)) data.put(key, saved.get(key));
                    }
                }
            }
            updates.put("p/" + player.getStringUUID(), data);
        }

        void changedSide(Container container, ItemStack[] previous, int offset) {
            for (int i = 0; i < container.getContainerSize(); ++i) {
                if (!ItemStack.matches(previous[offset + i], container.getItem(i))) {
                    container(container);
                    return;
                }
            }
        }

        // 双箱必须能一起重建。没有动过的另一半也要安排正常写入，避免留下永远无法确认的账。
        void ensurePair(net.minecraft.world.level.block.entity.ChestBlockEntity first,
                        net.minecraft.world.level.block.entity.ChestBlockEntity other) {
            if (first.getLevel() != level || other.getLevel() != level || other.isRemoved()) return;
            var pos = other.getBlockPos();
            if (!first.getBlockPos().relative(net.minecraft.world.level.block.ChestBlock
                    .getConnectedDirection(first.getBlockState())).equals(pos)) return;
            var record = updates.get(key(level, false, pos.getX() >> 4, pos.getZ() >> 4));
            if (record != null && record.getCompound("Edits").orElseThrow().contains(Long.toString(pos.asLong()))) return;
            var loaded = level.getChunkIfLoaded(pos);
            if (loaded == null || loaded.getBlockEntity(pos) != other) return;
            container(other);
            loaded.markUnsaved();
        }

        void container(Container container) {
            if (container instanceof CompoundContainer both) {
                container(both.container1);
                container(both.container2);
                return;
            }
            BlockEntity block = container instanceof BlockEntity direct ? direct
                    : container instanceof LecternBlockEntity.LecternInventory books ? books.getLectern() : null;
            if (block != null && block.getLevel() == level && !block.isRemoved()) {
                BlockPos pos = block.getBlockPos();
                var loaded = level.getChunkIfLoaded(pos);
                if (loaded == null || loaded.getBlockEntity(pos) != block) return;
                var out = TagValueOutput.createWithContext(problems, level.registryAccess());
                CompoundTag data;
                if (block instanceof net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity furnace) {
                    data = furnace.cocoheart$history.capture(furnace, out);
                } else {
                    block.saveWithFullMetadata(out);
                    data = out.buildResult();
                }
                var state = block instanceof net.minecraft.world.level.block.entity.ShelfBlockEntity
                        ? loaded.getBlockState(pos) : block.getBlockState();
                data.store("CocoHeartState", BlockState.CODEC, state);
                block(pos, data);
            } else if (container instanceof ContainerEntity && container instanceof Entity entity && entity.level() == level) {
                var rider = soleRider(entity);
                if (rider != null) {
                    player(rider);
                    cargo(entity, level, entity.chunkPosition(), "removed");
                } else if (!entity.moonrise$hasAnyPlayerPassengers()) {
                    cargo(entity, level, entity.chunkPosition(), "arrived");
                }
            }
        }

        void block(BlockPos pos, CompoundTag data) {
            edit(false, pos, Long.toString(pos.asLong()), data);
            // 新地形在第一次落盘前甚至没有可供修补的区块。每组最多留一份底图。
            var chunk = level.getChunkIfLoaded(pos);
            if (chunk != null && chunk.cocoheart$generatedHere) {
                var address = key(level, false, pos.getX() >> 4, pos.getZ() >> 4);
                var unit = updates.get(address);
                if (!unit.contains("Initial") && !level.getServer().cocoheart$items.groups.hasPending(address)) {
                    unit.put("Initial", SerializableChunkData.copyOf(level, chunk).write());
                }
            }
        }

        void removedDrop(ItemEntity item, ServerLevel source, int x, int z) {
            var removed = new CompoundTag();
            removed.putBoolean("CocoHeartDrop", false);
            edit(source, true, x, z, item.getStringUUID(), removed);
        }

        void spawned(ItemEntity item) {
            if (!item.valid || item.isRemoved() || item.level() != level || item.getItem().isEmpty()) return;
            item.cocoheart$tracked = true;
            drop(item);
        }

        void drop(ItemEntity entity) {
            drop(entity, false);
        }

        void retireOrigin(ItemEntity item) {
            var origin = item.cocoheart$storedAt;
            if (origin != null && !origin.equals(item.chunkPosition())) {
                removedDrop(item, level, origin.x(), origin.z());
            }
        }

        void drop(ItemEntity entity, boolean transit) {
            if (entity.level() != level) return;
            var out = TagValueOutput.createWithContext(problems, level.registryAccess());
            boolean present = !entity.isRemoved() && !entity.getItem().isEmpty() && entity.save(out);
            var data = out.buildResult();
            retireOrigin(entity);
            entity.cocoheart$storedAt = present ? entity.chunkPosition() : null;
            data.putBoolean("CocoHeartDrop", present);
            if (transit) data.putBoolean("DropTransit", true);
            edit(true, entity.blockPosition(), entity.getStringUUID(), data);
        }

        void edit(boolean entities, BlockPos position, String id, CompoundTag value) {
            edit(level, entities, position.getX() >> 4, position.getZ() >> 4, id, value);
        }

        boolean cargo(Entity entity, ServerLevel world, ChunkPos pos, String movement) {
            return cargo(entity, world, pos, movement, null, null);
        }

        boolean cargo(Entity entity, ServerLevel world, ChunkPos pos, String movement, ServerLevel origin, ChunkPos from) {
            var record = new CompoundTag();
            record.putString("CargoMove", movement);
            record.putString("id", BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
            if (!movement.equals("removed")) {
                var out = TagValueOutput.createWithContext(problems, level.registryAccess());
                CompoundTag saved;
                if (entity instanceof net.minecraft.world.entity.vehicle.minecart.AbstractMinecartContainer cart) {
                    saved = cart.cocoheart$contents.snapshot(cart, out);
                    if (saved == null) return false;
                } else {
                    if (!entity.save(out)) return false;
                    saved = out.buildResult();
                }
                // 乘客可能上次还是独立实体。只按整船实际存下的身份清除出发区块的旧副本。
                if (origin != null && saved.contains("Passengers")) retireRiders(saved, origin, from);
                record.put("CargoSnapshot", saved);
            }
            edit(world, true, pos.x(), pos.z(), entity.getStringUUID(), record);
            return true;
        }

        private void retireRiders(CompoundTag vehicle, ServerLevel origin, ChunkPos from) {
            for (var tag : vehicle.getListOrEmpty("Passengers")) {
                var rider = (CompoundTag) tag;
                String type = rider.getString("id").orElseThrow();
                if ("minecraft:player".equals(type)) throw new IllegalStateException("Player stored as cargo passenger");
                var id = rider.read("UUID", net.minecraft.core.UUIDUtil.CODEC).orElseThrow();
                var remove = new CompoundTag();
                remove.putString("id", type);
                remove.putString("CargoMove", "removed");
                edit(origin, true, from.x(), from.z(), id.toString(), remove);
                if (rider.contains("Passengers")) retireRiders(rider, origin, from);
            }
        }

        void edit(ServerLevel world, boolean entities, int x, int z, String id, CompoundTag value) {
            var unit = updates.computeIfAbsent(key(world, entities, x, z), unused -> {
                var address = new CompoundTag();
                address.putString("Dimension", world.dimension().identifier().toString());
                address.putInt("X", x);
                address.putInt("Z", z);
                address.putBoolean("Entities", entities);
                address.put("Edits", new CompoundTag());
                return address;
            });
            unit.getCompound("Edits").orElseThrow().put(id, value);
        }

        void commit() {
            if (level.noSave()) return;
            if (!problems.isEmpty()) throw new IllegalStateException(problems.getReport());
            level.getServer().cocoheart$items.groups.record(updates);
            // 有些载具路径在准备快照后决定不交接，不能提前改变玩家的正式标记。
            if (stagedTrades != null) stagedTrades.forEach((user, state) -> user.cocoheart$tradeState = state);
        }
    }
}
