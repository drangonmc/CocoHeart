package cn.hotcoco.cocoheart.compatibility;

import io.papermc.paper.plugin.configuration.PluginMeta;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarFile;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitRunnable;

import static cn.hotcoco.cocoheart.compatibility.MessagePlugins.require;

/**
 * SimpleAnnouncer 1.0 的独立适配。该版只在启用时加载配置，唯一的周期回调只广播文字。
 * 仅在服主逐份确认和完整发行包复核都通过后使用。其他版本仍按普通插件规则检查。
 */
public final class SimpleAnnouncerAdapter implements CodeTransform {
    private static final String ROOT = "com/crimsonwarpedcraft/exampleplugin/ExamplePlugin";
    private static final String ARCHIVE = "dfe759a70b5eeb212d9ead719180b9840a359712b1eb2d80f989068fce592802";
    private static final Map<String, String> CODE = Map.of(
            ROOT, "64f4746c907fca05c02cefaff80f3bcc8fb3dbd8e0bd812aede86d2f71d1b254",
            ROOT + "$1", "14759d750067447d4f66735fc1599b88daa69cc942c6b73deec55188acd2facc",
            ROOT + "$Announcement", "1ba769fcf273af6c7e21f06e2440d019a6033537eaa10d5edf2404b4b1e94e29");
    private boolean discard;
    private int calls;

    private SimpleAnnouncerAdapter() {}

    private static boolean matches(PluginMeta meta) {
        return meta.getName().equals("SimpleAnnouncer") && meta.getVersion().equals("1.0")
                && meta.getMainClass().equals(ROOT.replace('/', '.'));
    }

    private static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    static boolean reviewed(JarFile jar, PluginMeta meta, String digest, Set<String> helpers) throws IOException {
        if (!matches(meta) || !ARCHIVE.equals(digest)) return false;
        require(helpers.equals(Set.of(ROOT + "$1.class", ROOT + "$Announcement.class")), "公告辅助文件不符");
        for (var entry : CODE.entrySet()) {
            require(entry.getValue().equals(hash(TextHelpers.read(jar, entry.getKey() + ".class"))), "公告文件内容已变更");
        }
        return true;
    }

    static byte[] adapt(PluginMeta meta, byte[] bytes) {
        if (!matches(meta) || !CODE.get(ROOT).equals(hash(bytes))) return null;
        var adapter = new SimpleAnnouncerAdapter();
        var parser = ClassFile.of();
        var result = parser.transformClass(parser.parse(bytes), ClassTransform.transformingMethodBodies(
                method -> method.methodName().equalsString("onEnable"), adapter));
        require(adapter.calls == 1 && !adapter.discard, "公告入口与已验证版本不一致");
        return result;
    }

    @Override
    public void accept(CodeBuilder code, CodeElement element) {
        if (discard && element instanceof Instruction insn) {
            require(insn.opcode() == Opcode.POP, "公告任务使用了返回值");
            discard = false;
            return;
        }
        if (element instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKEVIRTUAL
                && call.owner().asInternalName().equals(ROOT + "$1") && call.name().equalsString("runTaskTimer")
                && call.type().equalsString("(Lorg/bukkit/plugin/Plugin;JJ)Lorg/bukkit/scheduler/BukkitTask;")) {
            code.invokestatic(ClassDesc.of(SimpleAnnouncerAdapter.class.getName()), "start",
                    MethodTypeDesc.ofDescriptor("(Lorg/bukkit/scheduler/BukkitRunnable;Lorg/bukkit/plugin/Plugin;JJ)V"));
            calls++;
            discard = true;
            return;
        }
        code.with(element);
    }

    public static void start(BukkitRunnable announcement, Plugin owner, long delay, long period) {
        require(matches(owner.getPluginMeta()) && announcement.getClass().getClassLoader() == owner.getClass().getClassLoader()
                && announcement.getClass().getName().equals((ROOT + "$1").replace('/', '.')), "公告任务来源不符");
        int minutes = owner.getConfig().getInt("frequency", 10);
        require(delay == 0 && minutes > 0 && period == minutes * 1200L, "公告间隔必须是有效的正整数分钟");
        // 沿用插件的原始回调和所有权。Folia 停用插件时也会取消对应的全局任务。
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(owner, task -> announcement.run(), 1, period);
    }
}
