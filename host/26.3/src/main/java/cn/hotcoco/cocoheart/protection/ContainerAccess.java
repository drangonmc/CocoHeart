package cn.hotcoco.cocoheart.protection;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.AbstractMountInventoryMenu;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.ShelfBlock;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
import net.minecraft.world.level.block.entity.ShelfBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;

/** 保护插件只判断能否做这件事，不在回调中搬物或加载区块。多个保护须全部同意。 */
public final class ContainerAccess {
    public enum Action { OPEN, CHANGE, TAKE, INSERT }
    public enum Result { ALLOW, DENY, UNAVAILABLE }

    /** 自动运输的 player 为空。移动容器以 vehicle 身份和当时的位置一起判断。 */
    public record Request(Action action, UUID player, UUID world, int x, int y, int z, UUID vehicle) {}

    @FunctionalInterface
    public interface Policy {
        boolean allows(Request request);
    }

    private static final Set<String> REQUIRED = ConcurrentHashMap.newKeySet();
    private static final ThreadLocal<Boolean> CHECKING = new ThreadLocal<>();
    private static final AtomicLong NEXT_WARNING = new AtomicLong();
    static {
        for (String value : System.getProperty("cocoheart.requiredContainerRules", "").split(",")) {
            if (!value.isBlank()) REQUIRED.add(value.strip());
        }
    }

    private ContainerAccess() {}

    /** 服务由 Bukkit 管理，在插件停用后不持有插件对象。名称保留到本次关服。 */
    public static synchronized void register(Plugin plugin, Policy policy) {
        if (!plugin.isEnabled()) throw new IllegalStateException("Inactive protection provider");
        var services = Bukkit.getServicesManager();
        for (var entry : services.getRegistrations(Policy.class)) {
            if (entry.getPlugin() == plugin) throw new IllegalStateException("Protection already registered");
        }
        java.util.Objects.requireNonNull(policy);
        boolean added = REQUIRED.add(plugin.getName());
        try {
            services.register(Policy.class, policy, plugin, ServicePriority.Normal);
        } catch (RuntimeException | Error ex) {
            // 已经由配置要求的规则不能因为本次注册失败而被删除。
            if (added && services.getRegistrations(Policy.class).stream().noneMatch(e -> e.getPlugin() == plugin)) {
                REQUIRED.remove(plugin.getName());
            }
            throw ex;
        }
    }

    public static boolean active() {
        return !REQUIRED.isEmpty();
    }

    private static Result unavailable(String name, Throwable cause) {
        long now = System.nanoTime();
        long limit = NEXT_WARNING.get();
        if ((limit == 0 || now - limit >= 0) && NEXT_WARNING.compareAndSet(limit, now + 10_000_000_000L)) {
            var logger = System.getLogger(ContainerAccess.class.getName());
            String message = "CocoHeart: container protection unavailable, operation refused (" + name + ")";
            if (cause == null) logger.log(System.Logger.Level.WARNING, message);
            else logger.log(System.Logger.Level.WARNING, message, cause);
        }
        return Result.UNAVAILABLE;
    }

    private static Result decide(Request request) {
        if (CHECKING.get() != null) return unavailable("nested request", null);
        CHECKING.set(Boolean.TRUE);
        try {
            int requiredCount = REQUIRED.size();
            var manager = Bukkit.getServicesManager();
            var services = manager.getRegistrations(Policy.class);
            for (String required : REQUIRED) {
                boolean found = false;
                for (var entry : services) {
                    var plugin = entry.getPlugin();
                    if (!required.equals(plugin.getName())) continue;
                    if (!plugin.isEnabled()) return unavailable(required, null);
                    try {
                        if (!entry.getProvider().allows(request)) return Result.DENY;
                    } catch (RuntimeException | LinkageError failure) {
                        return unavailable(required, failure);
                    }
                    if (!plugin.isEnabled()) return unavailable(required, null);
                    found = true;
                }
                if (!found) return unavailable(required, null);
            }

            // 回答期间其他插件也可以撤销或替换服务，哪怕插件本身仍启用且同名。
            // Folia 每次登记都会创建新条目。只认刚才逐一询问的那一批，不在这里重试回调。
            var current = manager.getRegistrations(Policy.class).iterator();
            for (var entry : services) {
                if (!current.hasNext() || current.next() != entry || !entry.getPlugin().isEnabled()) {
                    return unavailable("protection changed during check", null);
                }
            }
            // 必需名单只增不减，新增的服务可能尚未登记完成。
            if (current.hasNext() || REQUIRED.size() != requiredCount) {
                return unavailable("protection changed during check", null);
            }
            return Result.ALLOW;
        } finally {
            CHECKING.remove();
        }
    }

    /** 辅助操作也必须提供真正的操作者。这里的同意不能代替正常菜单和 Bukkit 事件。 */
    public static Result check(Container container, Action action, ServerPlayer actor) {
        if ((action == Action.OPEN || action == Action.CHANGE) && actor == null) return Result.DENY;
        if (!active()) return Result.ALLOW;
        if (container instanceof CompoundContainer both) {
            var first = check(both.container1, action, actor);
            return first == Result.ALLOW ? check(both.container2, action, actor) : first;
        }
        UUID player = actor == null ? null : actor.getUUID();
        // 讲台把书放在单独的容器里。虚拟讲台没有对应的世界方块，沿用原来的菜单事件。
        BlockEntity block = null;
        if (container instanceof BlockEntity storage) block = storage;
        if (container instanceof LecternBlockEntity.LecternInventory books && books.getLectern().real) {
            block = books.getLectern();
        }
        if (block != null) {
            var pos = block.getBlockPos();
            if (!(block.getLevel() instanceof ServerLevel world) || block.isRemoved()
                    || !TickThread.isTickThreadFor(world, pos) || actor != null && actor.level() != world) {
                return Result.UNAVAILABLE;
            }
            var loaded = world.getChunkIfLoaded(pos);
            if (loaded == null || loaded.getBlockEntity(pos) != block) return Result.UNAVAILABLE;
            return decide(new Request(action, player, world.getWorld().getUID(), pos.getX(), pos.getY(), pos.getZ(), null));
        }
        if (container instanceof Entity entity) {
            if (entity.isRemoved() || !TickThread.isTickThreadFor(entity)
                    || !(entity.level() instanceof ServerLevel world) || actor != null && actor.level() != world) {
                return Result.UNAVAILABLE;
            }
            var pos = entity.blockPosition();
            return decide(new Request(action, player, world.getWorld().getUID(), pos.getX(), pos.getY(), pos.getZ(), entity.getUUID()));
        }
        // 背包、合成预览与虚拟菜单继续走各自的原生检查。
        return Result.ALLOW;
    }

    public static boolean menu(AbstractContainerMenu menu, Player player, boolean change) {
        if (!active() || menu.slots.isEmpty()) return true;
        if (!(player instanceof ServerPlayer user)) return false;
        if (menu instanceof MerchantMenu trades) {
            Entity trader = trades.cocoheart$traderEntity();
            // 插件虚拟商店没有实际商人。保留原有事件与插件自己的规则。
            if (trader == null) return true;
            return notifyPlayer(user, entityMenu(trader, null, user, change));
        }
        var station = menu.cocoheart$station();
        if (station != null) {
            if (station == ContainerLevelAccess.NULL) return true;
            return notifyPlayer(user, station.evaluate((level, pos) -> {
                if (!(level instanceof ServerLevel world) || world != user.level()
                        || !TickThread.isTickThreadFor(world, pos)) return Result.UNAVAILABLE;
                var chunk = world.getChunkIfLoaded(pos);
                if (chunk == null) return Result.UNAVAILABLE;
                var before = chunk.getBlockState(pos);
                if (before.isAir()) return Result.UNAVAILABLE;
                var result = decideAt(user, world, pos, null, Action.OPEN);
                if (result != Result.ALLOW) return result;
                if (!sameBlock(world, pos, before, user)) return Result.UNAVAILABLE;
                if (change) {
                    result = decideAt(user, world, pos, null, Action.CHANGE);
                    if (result == Result.ALLOW && !sameBlock(world, pos, before, user)) return Result.UNAVAILABLE;
                }
                return result;
            }, Result.UNAVAILABLE));
        }
        if (menu instanceof AbstractMountInventoryMenu riding) {
            return notifyPlayer(user, entityMenu(riding.mount, riding, user, change));
        }
        return access(menu.slots.getFirst().container, user, change);
    }

    private static Result decideAt(ServerPlayer user, ServerLevel world, BlockPos pos, UUID owner, Action action) {
        return decide(new Request(action, user.getUUID(), world.getWorld().getUID(),
                pos.getX(), pos.getY(), pos.getZ(), owner));
    }

    private static boolean sameBlock(ServerLevel level, BlockPos pos, BlockState state, ServerPlayer player) {
        if (player.level() != level || !TickThread.isTickThreadFor(player)
                || !TickThread.isTickThreadFor(level, pos)) return false;
        var chunk = level.getChunkIfLoaded(pos);
        return chunk != null && chunk.getBlockState(pos) == state;
    }

    private static Result entityMenu(Entity entity, AbstractMountInventoryMenu riding, ServerPlayer user, boolean change) {
        if (!TickThread.isTickThreadFor(user) || user.isRemoved() || !TickThread.isTickThreadFor(entity)
                || entity.isRemoved() || entity.level() != user.level()) return Result.UNAVAILABLE;
        ServerLevel level = user.level();
        BlockPos pos = entity.blockPosition();
        Result result = decideAt(user, level, pos, entity.getUUID(), Action.OPEN);
        if (result != Result.ALLOW) return result;
        if (!sameEntity(entity, riding, user, level, pos)) return Result.UNAVAILABLE;
        if (change) {
            result = decideAt(user, level, pos, entity.getUUID(), Action.CHANGE);
            if (result == Result.ALLOW && !sameEntity(entity, riding, user, level, pos)) return Result.UNAVAILABLE;
        }
        return result;
    }

    // 回调可能挪走坐骑，甚至更换它的背包。原位置的答复不能用于新位置或新背包。
    private static boolean sameEntity(Entity entity, AbstractMountInventoryMenu riding,
                                      ServerPlayer user, ServerLevel level, BlockPos pos) {
        return TickThread.isTickThreadFor(entity) && TickThread.isTickThreadFor(user)
                && !entity.isRemoved() && !user.isRemoved() && entity.level() == level && user.level() == level
                && entity.blockPosition().equals(pos) && (riding == null || riding.stillValid(user));
    }

    /** 放书通过方块交互直接完成，不会先打开讲台窗口。 */
    public static boolean canPlaceBook(LecternBlockEntity desk, ServerPlayer user) {
        return !active() || !desk.real || (!desk.hasBook() && access(desk.bookAccess, user, true));
    }

    private static boolean access(Container storage, ServerPlayer user, boolean change) {
        var result = check(storage, Action.OPEN, user);
        if (result == Result.ALLOW && change) result = check(storage, Action.CHANGE, user);
        return notifyPlayer(user, result);
    }

    /** 先取得原版会交换的全部置物架。任何一侧拒绝时，不能先交换另一侧。 */
    public static List<ShelfBlockEntity> shelves(ServerPlayer user, ServerLevel level,
                                                 BlockPos pos, BlockState state, ShelfBlockEntity clicked) {
        // 侧链更新后，方块实体仍可能记着连接前的形态。以当前区块的方块为准。
        if (!(state.getBlock() instanceof ShelfBlock shelf) || !present(user, level, clicked)
                || level.getBlockState(pos) != state) return unavailableShelves(user);
        boolean powered = state.getValue(ShelfBlock.POWERED);
        if (powered) {
            // 原版侧链最多向每侧探测两格，先确保这一步不会跨地区或强载地形。
            var side = shelf.getFacing(state).getClockWise();
            for (int step = 1; step < shelf.getMaxChainLength(); step++) {
                if (!local(level, pos.relative(side, step)) || !local(level, pos.relative(side, -step))) {
                    return unavailableShelves(user);
                }
            }
        }
        var positions = powered ? shelf.getAllBlocksConnectedTo(level, pos) : List.of(pos);
        if (positions.isEmpty() || positions.size() > shelf.getMaxChainLength()) return unavailableShelves(user);
        var parts = new java.util.ArrayList<ShelfBlockEntity>(positions.size());
        for (var location : positions) {
            if (!(level.getBlockEntity(location) instanceof ShelfBlockEntity part) || !present(user, level, part)) {
                return unavailableShelves(user);
            }
            parts.add(part);
        }
        if (active()) {
            for (var part : parts) {
                // 前一个回调可能更换了架子。先核对实体，避免将结构变化误报为权限服务故障。
                if (!present(user, level, part)) return unavailableShelves(user);
                if (!notifyPlayer(user, check(part, Action.OPEN, user))) return List.of();
                if (!present(user, level, part)) return unavailableShelves(user);
                if (!notifyPlayer(user, check(part, Action.CHANGE, user))) return List.of();
            }
            // 回答期间插件可能移动玩家或改变架子。不能拿旧的许可操作替换后的方块。
            for (var part : parts) if (!present(user, level, part)) return unavailableShelves(user);
            if (level.getBlockState(pos) != state || (powered && !shelf.getAllBlocksConnectedTo(level, pos).equals(positions))) {
                return unavailableShelves(user);
            }
        }
        return parts;
    }

    private static boolean local(ServerLevel level, BlockPos pos) {
        return TickThread.isTickThreadFor(level, pos) && level.getChunkIfLoaded(pos) != null;
    }

    private static boolean present(ServerPlayer user, ServerLevel level, ShelfBlockEntity part) {
        return user.level() == level && !user.isRemoved() && TickThread.isTickThreadFor(user)
                && !part.isRemoved() && part.getLevel() == level && local(level, part.getBlockPos())
                && level.getBlockEntity(part.getBlockPos()) == part;
    }

    private static List<ShelfBlockEntity> unavailableShelves(ServerPlayer user) {
        notice(user, "置物架状态已变化或相邻区域尚未就绪，请稍后再试。",
                "Shelf changed or a nearby area is not ready. Try again later.");
        return List.of();
    }

    public static boolean direct(ServerPlayer player, ServerLevel level, net.minecraft.core.BlockPos pos) {
        if (!active()) return true;
        var block = level.getBlockEntity(pos);
        if (block instanceof net.minecraft.world.level.block.entity.ChiseledBookShelfBlockEntity
                || block instanceof net.minecraft.world.level.block.entity.DecoratedPotBlockEntity
                || block instanceof net.minecraft.world.level.block.entity.JukeboxBlockEntity) {
            return access((Container) block, player, true);
        }
        return true;
    }

    private static boolean notifyPlayer(ServerPlayer user, Result result) {
        if (result == Result.ALLOW) return true;
        if (result == Result.DENY) {
            notice(user, "你没有权限操作这个容器。", "You do not have permission to use this container.");
        } else {
            notice(user, "暂时无法确认容器权限，请稍后再试。", "Container permissions unavailable. Try again later.");
        }
        return false;
    }

    private static void notice(ServerPlayer user, String chinese, String english) {
        if (!TickThread.isTickThreadFor(user) || user.isRemoved() || user.connection == null) return;
        long now = System.nanoTime();
        if (user.cocoheart$nextAccessNotice != 0 && now - user.cocoheart$nextAccessNotice < 0L) return;
        user.cocoheart$nextAccessNotice = now + 1_000_000_000L;
        String message = user.language != null && user.language.startsWith("zh") ? chinese : english;
        user.sendSystemMessage(Component.literal(message), true);
    }

    /** 只用于已打开的菜单。插件处理事件时可能换了窗口，不能继续写旧窗口或关闭新窗口。 */
    public static boolean canChange(AbstractContainerMenu expected, Player player) {
        if (player.containerMenu != expected) return false;
        if (!active()) return true;
        boolean allowed = menu(expected, player, true);
        if (player.containerMenu != expected) return false;
        if (!allowed && player instanceof ServerPlayer user) user.closeContainer();
        return allowed;
    }

    public static boolean transfer(Container from, Container to) {
        if (!active()) return true;
        return (from == null || check(from, Action.TAKE, null) == Result.ALLOW)
                && check(to, Action.INSERT, null) == Result.ALLOW;
    }
}
