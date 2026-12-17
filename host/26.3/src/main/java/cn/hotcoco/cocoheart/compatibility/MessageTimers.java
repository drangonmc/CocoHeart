package cn.hotcoco.cocoheart.compatibility;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.List;
import java.util.Set;

import static cn.hotcoco.cocoheart.compatibility.MessagePlugins.require;

/** 只接管一段完整调用。取得旧调度器、传入本插件和单个玩家、固定刻数，并忽略任务返回值。 */
public final class MessageTimers implements CodeTransform {
    private static final String SCHEDULER = "org/bukkit/scheduler/BukkitScheduler";
    private static final String CAPTURE = "(Lorg/bukkit/entity/Player;)Ljava/lang/Runnable;";
    static final String BODY = "(Lorg/bukkit/entity/Player;)V";
    private static final String CONSUMER = "(Lorg/bukkit/entity/Player;)Ljava/util/function/Consumer;";
    static final String CANCELLABLE_BODY = "(Lorg/bukkit/entity/Player;Lorg/bukkit/scheduler/BukkitTask;)V";
    private static final String CANCEL_TIMER = "(Lorg/bukkit/plugin/Plugin;Ljava/util/function/Consumer;JJ)V";
    private static final String RETURN = ")Lorg/bukkit/scheduler/BukkitTask;";
    private static final String PARAMETERS = "(Lorg/bukkit/plugin/Plugin;Ljava/lang/Runnable;";
    private static final ClassDesc BRIDGE = ClassDesc.of("cn.hotcoco.cocoheart.compatibility.MessageTasks");
    private boolean skipPop;

    private MessageTimers() {}

    static boolean isBody(String signature) {
        return signature.equals(BODY) || signature.equals(CANCELLABLE_BODY);
    }

    static boolean scheduler(Instruction insn) {
        return insn instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESTATIC
                && call.owner().asInternalName().equals("org/bukkit/Bukkit")
                && call.name().equalsString("getScheduler") && call.type().equalsString("()L" + SCHEDULER + ";");
    }

    static int endOfCall(List<Instruction> body, int i, String owner, Set<String> callbacks, boolean join) {
        require(i + 5 < body.size() && body.get(i + 1) instanceof LoadInstruction self && self.slot() == 0
                && body.get(i + 2) instanceof LoadInstruction
                && body.get(i + 3) instanceof InvokeDynamicInstruction, "任务必须直接绑定一位玩家");
        var capture = (InvokeDynamicInstruction) body.get(i + 3);
        var args = capture.bootstrapArgs();
        boolean consumer = capture.type().equalsString(CONSUMER) && capture.name().equalsString("accept");
        String signature = consumer ? CANCELLABLE_BODY : BODY;
        require((consumer || capture.type().equalsString(CAPTURE) && capture.name().equalsString("run"))
                && capture.bootstrapMethod().owner().descriptorString().equals("Ljava/lang/invoke/LambdaMetafactory;")
                && capture.bootstrapMethod().methodName().equals("metafactory")
                && args.size() == 3 && args.get(1) instanceof DirectMethodHandleDesc target
                && target.kind() == DirectMethodHandleDesc.Kind.STATIC
                && target.owner().descriptorString().equals("L" + owner + ";")
                && target.invocationType().descriptorString().equals(signature) && callbacks.contains(target.methodName() + signature),
                "只支持捕获本次玩家的消息回调");
        int next = i + 4;
        while (next < body.size() && body.get(next) instanceof ConstantInstruction constant
                && constant.constantValue() instanceof Long ticks) {
            require(ticks >= (next == i + 4 ? 0 : 1) && ticks <= Integer.MAX_VALUE, "等待时间或周期超出范围");
            next++;
        }
        int times = next - i - 4;
        if (consumer) {
            require(join && times == 2 && next < body.size() && body.get(next) instanceof InvokeInstruction timer
                    && timer.opcode() == Opcode.INVOKEINTERFACE && timer.owner().asInternalName().equals(SCHEDULER)
                    && timer.name().equalsString("runTaskTimer") && timer.type().equalsString(CANCEL_TIMER),
                    "仅允许在入服周期提醒内取消自身");
            return next;
        }
        require(next + 1 < body.size() && body.get(next) instanceof InvokeInstruction
                && body.get(next + 1).opcode() == Opcode.POP, "不接管保存或操作任务句柄的插件");
        var call = (InvokeInstruction) body.get(next);
        String name = switch (times) {
            case 0 -> "runTask";
            case 1 -> "runTaskLater";
            case 2 -> "runTaskTimer";
            default -> throw new IllegalArgumentException("不支持的任务参数");
        };
        require(times != 2 || join, "重复消息只支持在玩家加入时登记");
        require(call.opcode() == Opcode.INVOKEINTERFACE && call.owner().asInternalName().equals(SCHEDULER)
                && call.name().equalsString(name) && call.type().equalsString(PARAMETERS + "J".repeat(times) + RETURN),
                "无法确认旧任务的执行范围");
        return next + 1;
    }

    /** 类加载时只调整内存中的已核对入口，插件原件和原生 Folia 类保持原样。 */
    public static byte[] adapt(io.papermc.paper.plugin.configuration.PluginMeta plugin, byte[] bytes) {
        if (plugin.isFoliaSupported()) return bytes;
        byte[] announcement = SimpleAnnouncerAdapter.adapt(plugin, bytes);
        if (announcement != null) return announcement;
        var classFile = ClassFile.of();
        var model = classFile.parse(bytes);
        String owner = plugin.getMainClass().replace('.', '/');
        if (!model.thisClass().asInternalName().equals(owner)) return bytes;
        try {
            if (!MessageCode.verify(bytes, owner, new java.util.HashSet<>())) return bytes;
        } catch (IllegalArgumentException outsideScope) {
            // 直接调用类处理器不代表通过旧插件入口。未识别的类原样交回原有加载流程。
            return bytes;
        }
        return classFile.transformClass(model, ClassTransform.transformingMethodBodies(
                CodeTransform.ofStateful(MessageTimers::new)));
    }

    @Override
    public void accept(CodeBuilder builder, CodeElement element) {
        if (skipPop && element instanceof Instruction instruction) {
            require(instruction.opcode() == Opcode.POP, "任务返回值被使用");
            skipPop = false;
            return;
        }
        if (element instanceof InvokeDynamicInstruction capture
                && (capture.type().equalsString(CAPTURE) || capture.type().equalsString(CONSUMER))) {
            builder.dup(); // 保留原玩家引用，不能根据名字找重新上线的另一位角色。
        } else if (element instanceof InvokeInstruction call && call.owner().asInternalName().equals(SCHEDULER)) {
            if (call.type().equalsString(CANCEL_TIMER)) {
                builder.invokestatic(BRIDGE, "repeat", MethodTypeDesc.ofDescriptor(
                        "(L" + SCHEDULER + ";Lorg/bukkit/plugin/Plugin;Lorg/bukkit/entity/Player;Ljava/util/function/Consumer;JJ)V"));
                return;
            }
            String descriptor = call.type().stringValue().replace(PARAMETERS,
                    "(L" + SCHEDULER + ";Lorg/bukkit/plugin/Plugin;Lorg/bukkit/entity/Player;Ljava/lang/Runnable;")
                    .replace(RETURN, ")V");
            builder.invokestatic(BRIDGE, call.name().stringValue(), MethodTypeDesc.ofDescriptor(descriptor));
            skipPop = true;
            return;
        }
        builder.with(element);
    }
}
