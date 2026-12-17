package cn.hotcoco.cocoheart.compatibility;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.FieldInstruction;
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
    private static final String COLOR = "net/kyori/adventure/text/format/TextColor";
    private static final Set<String> VALUES = Set.of("Ljava/lang/String;", "L" + COLOR + ";");
    private static final Set<String> MESSAGES = Set.of(
            "getName()Ljava/lang/String;",
            "hasPermission(Ljava/lang/String;)Z",
            "sendMessage(Ljava/lang/String;)V",
            "sendMessage(Lnet/kyori/adventure/text/Component;)V"
    );

    private MessageCode() {}

    static boolean verify(byte[] bytes, String owner, Set<String> helpers) {
        var model = ClassFile.of().parse(bytes);
        require(model.thisClass().asInternalName().equals(owner)
                && model.superclass().orElseThrow().asInternalName().equals(BASE), "入口不是普通 JavaPlugin");
        for (var field : model.fields()) {
            require(!field.flags().has(AccessFlag.STATIC) && VALUES.contains(field.fieldType().stringValue()),
                    "只支持启用时写入的文字和颜色");
        }
        require(model.interfaces().stream().allMatch(i -> i.asInternalName().equals("org/bukkit/event/Listener")
                        || i.asInternalName().equals("org/bukkit/command/CommandExecutor")),
                "额外接口或旧定时任务需要适配");
        boolean hasMessageEntry = false;
        Set<String> callbacks = new HashSet<>();
        for (var method : model.methods()) {
            if (method.flags().has(AccessFlag.STATIC) && method.flags().has(AccessFlag.PRIVATE)
                    && method.flags().has(AccessFlag.SYNTHETIC) && method.methodName().stringValue().startsWith("lambda$")
                    && MessageTimers.isBody(method.methodType().stringValue())) {
                callbacks.add(method.methodName().stringValue() + method.methodType().stringValue());
            }
        }
        boolean timers = false;
        for (var method : model.methods()) {
            String name = method.methodName().stringValue();
            String signature = method.methodType().stringValue();
            boolean callback = callbacks.contains(name + signature);
            require(!method.flags().has(AccessFlag.SYNCHRONIZED) && (callback || !method.flags().has(AccessFlag.STATIC))
                    && method.code().isPresent(), "不支持共享锁、静态初始化或外部实现");
            boolean init = name.equals("<init>") && signature.equals("()V");
            boolean enable = name.equals("onEnable") && signature.equals("()V");
            boolean entry = name.equals("onCommand") && signature.equals(COMMAND) || signature.equals(JOIN);
            boolean disable = name.equals("onDisable") && signature.equals("()V");
            require(init || enable || disable || entry || callback, "尚未支持的插件方法 " + name);
            timers |= verifyBody(method.code().orElseThrow(), owner, init, enable, disable,
                    entry ? callbacks : Set.of(), signature.equals(JOIN), helpers,
                    callback && signature.equals(MessageTimers.CANCELLABLE_BODY));
            hasMessageEntry |= entry;
        }
        require(hasMessageEntry, "没有可识别的消息入口");
        return timers;
    }

    private static boolean verifyBody(CodeModel code, String owner, boolean init, boolean enable, boolean disable,
                                      Set<String> callbacks, boolean join, Set<String> helpers, boolean cancellable) {
        var body = code.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
        int offset = -1;
        int through = -1;
        Set<Label> targets = new HashSet<>();
        for (var instruction : body) {
            if (instruction instanceof BranchInstruction branch) targets.add(branch.target());
        }
        boolean registered = false;
        Set<Label> visited = new HashSet<>();
        for (var element : code) {
            if (element instanceof LabelTarget mark) {
                require(offset >= through || !targets.contains(mark.label()), "不支持分支跳入任务登记中间");
                visited.add(mark.label());
            }
            if (!(element instanceof Instruction instruction)) continue;
            if (++offset <= through) continue;
            if (!callbacks.isEmpty() && MessageTimers.scheduler(instruction)) {
                through = MessageTimers.endOfCall(body, offset, owner, callbacks, join);
                continue;
            }
            if (instruction instanceof LoadInstruction || instruction instanceof StoreInstruction
                    || instruction instanceof ReturnInstruction || instruction.opcode() == Opcode.POP) continue;
            if (instruction instanceof ConstantInstruction value
                    && (value.constantValue() instanceof String || value.constantValue() instanceof Integer)) continue;
            if (instruction instanceof TypeCheckInstruction type && type.type().asInternalName().equals(PLAYER)) continue;
            if (instruction instanceof BranchInstruction branch && !visited.contains(branch.target())) continue;
            if (instruction instanceof InvokeInstruction call && call.name().equalsString("registerEvents")) registered = true;
            if (instruction instanceof FieldInstruction field) {
                require(!registered || field.opcode() != Opcode.PUTFIELD, "监听器登记后不允许再修改共享字段");
                String type = field.owner().asInternalName();
                if (field.opcode() == Opcode.GETSTATIC && type.equals("org/bukkit/ChatColor")
                        && field.type().stringValue().equals("Lorg/bukkit/ChatColor;")) continue;
                // 允许在构造或启用期间取好配置，禁止运行中向跨地区共享的字段写入。
                require(type.equals(owner) && VALUES.contains(field.type().stringValue())
                        && (field.opcode() == Opcode.GETFIELD || field.opcode() == Opcode.PUTFIELD && (init || enable)),
                        "运行时改写共享字段 " + field.name().stringValue());
                continue;
            }
            if (instruction instanceof InvokeDynamicInstruction dynamic && plainText(dynamic)) continue;
            if (instruction instanceof InvokeInstruction call) {
                String type = call.owner().asInternalName();
                String method = call.name().stringValue() + call.type().stringValue();
                if (cancellable && type.equals("org/bukkit/scheduler/BukkitTask")
                        && (method.equals("cancel()V") || method.equals("isCancelled()Z"))) continue;
                if (!init && !enable && !disable && TextHelpers.reference(call, owner, helpers)) continue;
                require(supported(type, method, owner, init, enable, disable),
                        "需要插件适配 " + type + "." + call.name().stringValue());
                continue;
            }
            throw new IllegalArgumentException("未验证的插件操作 " + instruction.opcode());
        }
        require(code.exceptionHandlers().isEmpty(), "包含未验证的异常处理");
        return through >= 0;
    }

    // 常见的加号拼接也会生成动态调用。只认编译器生成的文本拼接，不能放开任意回调。
    static boolean plainText(InvokeDynamicInstruction call) {
        var factory = call.bootstrapMethod();
        if (!factory.owner().descriptorString().equals("Ljava/lang/invoke/StringConcatFactory;")
                || !factory.methodName().equals("makeConcatWithConstants")
                || !call.typeSymbol().returnType().descriptorString().equals("Ljava/lang/String;")) return false;
        for (var input : call.typeSymbol().parameterList()) {
            if (!input.isPrimitive() && !input.descriptorString().equals("Ljava/lang/String;")) return false;
        }
        return call.bootstrapArgs().stream().allMatch(value -> value instanceof String);
    }

    private static boolean supported(String type, String method, String owner, boolean init, boolean enable, boolean disable) {
        boolean self = type.equals(owner) || type.equals(BASE);
        if (init) return type.equals(BASE) && method.equals("<init>()V")
                || type.equals(COLOR) && method.equals("color(I)L" + COLOR + ";");
        if (enable || disable) {
            if (self && method.equals("getLogger()Ljava/util/logging/Logger;")) return true;
            if (type.equals("java/util/logging/Logger")
                    && Set.of("info(Ljava/lang/String;)V", "warning(Ljava/lang/String;)V", "severe(Ljava/lang/String;)V")
                    .contains(method)) return true;
            if (disable) return false;
        }
        if (enable) {
            if (self) return Set.of("getServer()Lorg/bukkit/Server;", "saveDefaultConfig()V",
                    "getConfig()Lorg/bukkit/configuration/file/FileConfiguration;",
                    "getCommand(Ljava/lang/String;)Lorg/bukkit/command/PluginCommand;").contains(method);
            return type.equals("org/bukkit/configuration/file/FileConfiguration")
                    && method.equals("getString(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;")
                    || type.equals("org/bukkit/command/PluginCommand")
                    && method.equals("setExecutor(Lorg/bukkit/command/CommandExecutor;)V")
                    || (type.equals("org/bukkit/Server") || type.equals("org/bukkit/Bukkit"))
                    && method.equals("getPluginManager()Lorg/bukkit/plugin/PluginManager;")
                    || type.equals("org/bukkit/plugin/PluginManager")
                    && method.equals("registerEvents(Lorg/bukkit/event/Listener;Lorg/bukkit/plugin/Plugin;)V");
        }
        if (type.equals("org/bukkit/command/Command")) return method.equals("getName()Ljava/lang/String;");
        if (type.equals("java/util/Locale")) return method.equals("getLanguage()Ljava/lang/String;");
        if (type.equals("java/lang/String")) return Set.of("concat(Ljava/lang/String;)Ljava/lang/String;",
                "equals(Ljava/lang/Object;)Z", "equalsIgnoreCase(Ljava/lang/String;)Z",
                "valueOf(Ljava/lang/Object;)Ljava/lang/String;").contains(method);
        if (type.equals(PLAYER) && (method.equals("locale()Ljava/util/Locale;")
                || method.equals("getLocale()Ljava/lang/String;"))) return true;
        return ((type.equals(PLAYER) || type.equals(SENDER)) && MESSAGES.contains(method))
                || (type.equals(PLAYER) && (method.equals("getPing()I") || method.equals("getLevel()I")))
                || (type.equals("org/bukkit/event/player/PlayerJoinEvent") && method.equals("getPlayer()Lorg/bukkit/entity/Player;"))
                || (type.equals("java/lang/Integer") && method.equals("toString(I)Ljava/lang/String;"))
                || (type.equals("net/kyori/adventure/text/Component")
                && (method.equals("text(Ljava/lang/String;)Lnet/kyori/adventure/text/TextComponent;")
                || method.equals("text(Ljava/lang/String;L" + COLOR + ";)Lnet/kyori/adventure/text/TextComponent;")));
    }
}
