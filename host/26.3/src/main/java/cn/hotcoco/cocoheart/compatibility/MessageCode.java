package cn.hotcoco.cocoheart.compatibility;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.TypeCheckInstruction;
import java.lang.reflect.AccessFlag;
import java.util.HashSet;
import java.util.Set;

import static cn.hotcoco.cocoheart.compatibility.MessagePlugins.require;

/** 仅识别简单的命令回复和入服提示。无法归类就交回 Folia 原有处理。 */
final class MessageCode {
    private static final String BASE = "org/bukkit/plugin/java/JavaPlugin";
    private static final String PLAYER = "org/bukkit/entity/Player";
    private static final String SENDER = "org/bukkit/command/CommandSender";
    private static final String COMMAND = "(Lorg/bukkit/command/CommandSender;Lorg/bukkit/command/Command;Ljava/lang/String;[Ljava/lang/String;)Z";
    private static final String JOIN = "(Lorg/bukkit/event/player/PlayerJoinEvent;)V";
    private static final Set<String> MESSAGES = Set.of(
            "getName()Ljava/lang/String;",
            "hasPermission(Ljava/lang/String;)Z",
            "sendMessage(Ljava/lang/String;)V",
            "sendMessage(Lnet/kyori/adventure/text/Component;)V"
    );

    private MessageCode() {}

    static void verify(byte[] bytes, String owner) {
        var model = ClassFile.of().parse(bytes);
        require(model.thisClass().asInternalName().equals(owner)
                && model.superclass().orElseThrow().asInternalName().equals(BASE), "入口不是普通 JavaPlugin");
        require(model.fields().isEmpty(), "插件有自己的字段，无法确认跨地区共享状态");
        require(model.interfaces().stream().allMatch(i -> i.asInternalName().equals("org/bukkit/event/Listener")),
                "额外接口或旧定时任务需要适配");
        boolean hasMessageEntry = false;
        for (var method : model.methods()) {
            String name = method.methodName().stringValue();
            String signature = method.methodType().stringValue();
            require(!method.flags().has(AccessFlag.SYNCHRONIZED) && !method.flags().has(AccessFlag.STATIC)
                    && method.code().isPresent(), "不支持共享锁、静态初始化或外部实现");
            boolean init = name.equals("<init>") && signature.equals("()V");
            boolean enable = name.equals("onEnable") && signature.equals("()V");
            boolean entry = name.equals("onCommand") && signature.equals(COMMAND) || signature.equals(JOIN);
            require(init || enable || entry, "尚未支持的插件方法 " + name);
            verifyBody(method.code().orElseThrow(), owner, init, enable);
            hasMessageEntry |= entry;
        }
        require(hasMessageEntry, "没有可识别的消息入口");
    }

    private static void verifyBody(CodeModel code, String owner, boolean init, boolean enable) {
        Set<Label> visited = new HashSet<>();
        for (var element : code) {
            if (element instanceof LabelTarget mark) visited.add(mark.label());
            if (!(element instanceof Instruction instruction)) continue;
            if (instruction instanceof LoadInstruction || instruction instanceof StoreInstruction
                    || instruction instanceof ReturnInstruction || instruction.opcode() == Opcode.POP) continue;
            if (instruction instanceof ConstantInstruction value
                    && (value.constantValue() instanceof String || value.constantValue() instanceof Integer)) continue;
            if (instruction instanceof TypeCheckInstruction type && type.type().asInternalName().equals(PLAYER)) continue;
            if (instruction instanceof BranchInstruction branch && !visited.contains(branch.target())) continue;
            if (instruction instanceof InvokeDynamicInstruction dynamic && plainText(dynamic)) continue;
            if (instruction instanceof InvokeInstruction call) {
                String type = call.owner().asInternalName();
                String method = call.name().stringValue() + call.type().stringValue();
                require(supported(type, method, owner, init, enable),
                        "需要插件适配 " + type + "." + call.name().stringValue());
                continue;
            }
            throw new IllegalArgumentException("未验证的插件操作 " + instruction.opcode());
        }
        require(code.exceptionHandlers().isEmpty(), "包含未验证的异常处理");
    }

    // 常见的加号拼接也会生成动态调用。只认编译器生成的文本拼接，不能放开任意回调。
    private static boolean plainText(InvokeDynamicInstruction call) {
        var factory = call.bootstrapMethod();
        if (!factory.owner().descriptorString().equals("Ljava/lang/invoke/StringConcatFactory;")
                || !factory.methodName().equals("makeConcatWithConstants")
                || !call.typeSymbol().returnType().descriptorString().equals("Ljava/lang/String;")) return false;
        for (var input : call.typeSymbol().parameterList()) {
            if (!input.isPrimitive() && !input.descriptorString().equals("Ljava/lang/String;")) return false;
        }
        return call.bootstrapArgs().stream().allMatch(value -> value instanceof String);
    }

    private static boolean supported(String type, String method, String owner, boolean init, boolean enable) {
        if (init) return type.equals(BASE) && method.equals("<init>()V");
        if (enable) {
            return (type.equals(owner) || type.equals(BASE)) && method.equals("getServer()Lorg/bukkit/Server;")
                    || (type.equals("org/bukkit/Server") || type.equals("org/bukkit/Bukkit"))
                    && method.equals("getPluginManager()Lorg/bukkit/plugin/PluginManager;")
                    || type.equals("org/bukkit/plugin/PluginManager")
                    && method.equals("registerEvents(Lorg/bukkit/event/Listener;Lorg/bukkit/plugin/Plugin;)V");
        }
        return ((type.equals(PLAYER) || type.equals(SENDER)) && MESSAGES.contains(method))
                || (type.equals(PLAYER) && (method.equals("getPing()I") || method.equals("getLevel()I")))
                || (type.equals("org/bukkit/event/player/PlayerJoinEvent") && method.equals("getPlayer()Lorg/bukkit/entity/Player;"))
                || (type.equals("java/lang/String") && method.equals("concat(Ljava/lang/String;)Ljava/lang/String;"))
                || (type.equals("java/lang/Integer") && method.equals("toString(I)Ljava/lang/String;"))
                || (type.equals("net/kyori/adventure/text/Component")
                && method.equals("text(Ljava/lang/String;)Lnet/kyori/adventure/text/TextComponent;"));
    }
}
