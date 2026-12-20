package cn.hotcoco.cocoheart.verify;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.function.BiPredicate;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 单独装入的试验箱锁。插件保持启用，在回答指定请求时撤下规则或换成拒绝规则。 */
public final class BoxRule extends JavaPlugin {
    public boolean denied;
    public String withdrawOn;
    public String replaceOn;
    public int changes;

    @Override
    public void onEnable() {
        if (!"127.0.0.1".equals(Bukkit.getIp()) ||
                !java.util.Set.of("cocoheart_trial_boundary", "cocoheart_trial_special", "cocoheart_trial_workbench", "cocoheart_trial_haul", "cocoheart_trial_fair", "cocoheart_trial_outage")
                        .contains(Bukkit.getWorlds().getFirst().getName())) {
            throw new IllegalStateException("isolated test only");
        }
    }

    public void install() {
        denied = false;
        register(this, (action, vehicle) -> {
            if (denied) return false;
            boolean replace = action.equals(replaceOn);
            if (replace || action.equals(withdrawOn)) {
                withdrawOn = replaceOn = null;
                changes++;
                Bukkit.getServicesManager().unregisterAll(this);
                if (replace) {
                    install();
                    denied = true;
                }
            }
            return true;
        });
    }

    // 试验插件和其他试验一起对普通 Folia 编译，运行时才取得核心提供的规则类型。
    public static void register(Plugin owner, BiPredicate<String, UUID> policy) {
        registerPosition(owner, (action, vehicle, x) -> policy.test(action, vehicle));
    }

    @FunctionalInterface
    public interface PositionRule {
        boolean allows(String action, UUID vehicle, int x);
    }

    public static void registerPosition(Plugin owner, PositionRule policy) {
        registerActor(owner, (action, vehicle, x, player) -> policy.allows(action, vehicle, x));
    }

    @FunctionalInterface
    public interface ActorRule {
        boolean allows(String action, UUID vehicle, int x, UUID player);
    }

    public static void registerActor(Plugin owner, ActorRule policy) {
        try {
            var api = Class.forName("cn.hotcoco.cocoheart.protection.ContainerAccess");
            var rule = Class.forName(api.getName() + "$Policy");
            var proxy = Proxy.newProxyInstance(rule.getClassLoader(), new Class<?>[]{rule}, (self, method, args) -> {
                return switch (method.getName()) {
                    case "equals" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    case "toString" -> owner.getName();
                    case "allows" -> {
                        var request = args[0];
                        var type = request.getClass();
                        yield policy.allows(type.getMethod("action").invoke(request).toString(),
                                (UUID) type.getMethod("vehicle").invoke(request), (int) type.getMethod("x").invoke(request),
                                (UUID) type.getMethod("player").invoke(request));
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                };
            });
            api.getMethod("register", Plugin.class, rule).invoke(null, owner, proxy);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("test protection registration", failure);
        }
    }
}
