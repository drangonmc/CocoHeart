package cn.hotcoco.cocoheart.protection;

import ca.spottedleaf.moonrise.common.util.TickThread;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LecternBlockEntity;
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
        if (menu instanceof net.minecraft.world.inventory.AbstractMountInventoryMenu riding) {
            var horse = riding.mount;
            if (!TickThread.isTickThreadFor(horse) || horse.isRemoved() || horse.level() != user.level()) {
                return notifyPlayer(user, Result.UNAVAILABLE);
            }
            var pos = horse.blockPosition();
            var id = user.level().getWorld().getUID();
            Result result = decide(new Request(Action.OPEN, user.getUUID(), id, pos.getX(), pos.getY(), pos.getZ(), horse.getUUID()));
            if (change && result == Result.ALLOW) {
                result = decide(new Request(Action.CHANGE, user.getUUID(), id, pos.getX(), pos.getY(), pos.getZ(), horse.getUUID()));
            }
            return notifyPlayer(user, result);
        }
        return access(menu.slots.getFirst().container, user, change);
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
        if (user.connection != null && (user.cocoheart$nextAccessNotice == 0
                || System.nanoTime() - user.cocoheart$nextAccessNotice >= 0L)) {
            user.cocoheart$nextAccessNotice = System.nanoTime() + 1_000_000_000L;
            boolean chinese = user.language != null && user.language.startsWith("zh");
            String message = result == Result.DENY
                    ? (chinese ? "你没有权限操作这个容器。" : "You do not have permission to use this container.")
                    : (chinese ? "暂时无法确认容器权限，请稍后再试。" : "Container permissions unavailable. Try again later.");
            user.sendSystemMessage(Component.literal(message), true);
        }
        return false;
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
