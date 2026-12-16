package cn.hotcoco.cocoheart.compatibility;

import java.io.IOException;
import java.lang.classfile.ClassFile;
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
import java.lang.reflect.AccessFlag;
import java.util.HashSet;
import java.util.Set;
import java.util.jar.JarFile;

import static cn.hotcoco.cocoheart.compatibility.MessagePlugins.require;

/** 辅助类只能把文字和整数拼成新文字。每个类、每个方法都要检查，包括未使用的方法。 */
final class TextHelpers {
    private static final String STRING = "Ljava/lang/String;";
    private static final Set<String> SIGNATURES = Set.of(
            "(" + STRING + "I)" + STRING, "(" + STRING + STRING + ")" + STRING,
            "(I)" + STRING, "(" + STRING + ")" + STRING);

    private TextHelpers() {}

    static byte[] read(JarFile jar, String path) throws IOException {
        try (var in = jar.getInputStream(jar.getJarEntry(path))) {
            var bytes = in.readNBytes(65537);
            require(bytes.length <= 65536, "消息类超过本批适用范围");
            return bytes;
        }
    }

    static boolean reference(InvokeInstruction call, String owner, Set<String> needed) {
        String type = call.owner().asInternalName();
        if (call.opcode() != Opcode.INVOKESTATIC || !SIGNATURES.contains(call.type().stringValue())
                || type.equals(owner) || !samePackage(type, owner)) return false;
        needed.add(type + "." + call.name().stringValue() + call.type().stringValue());
        return true;
    }

    private static boolean samePackage(String type, String owner) {
        int boundary = owner.lastIndexOf('/');
        return boundary > 0 && type.lastIndexOf('/') == boundary && owner.regionMatches(0, type, 0, boundary);
    }

    static void check(JarFile jar, String owner, Set<String> paths, Set<String> needed) throws IOException {
        for (String path : paths) {
            String type = path.substring(0, path.length() - 6);
            var model = ClassFile.of().parse(read(jar, path));
            require(type.equals(model.thisClass().asInternalName()) && samePackage(type, owner)
                    && model.superclass().orElseThrow().asInternalName().equals("java/lang/Object")
                    && model.interfaces().isEmpty() && model.fields().isEmpty(), "辅助类必须同包且无字段或额外接口");
            boolean used = false;
            for (var method : model.methods()) {
                String name = method.methodName().stringValue();
                String desc = method.methodType().stringValue();
                boolean init = name.equals("<init>") && desc.equals("()V");
                require(init || (method.flags().has(AccessFlag.STATIC) && !method.flags().has(AccessFlag.SYNCHRONIZED)
                        && SIGNATURES.contains(desc)), "辅助方法只接受基本文字格式");
                var code = method.code().orElseThrow();
                require(code.exceptionHandlers().isEmpty(), "辅助方法含有未核对的异常处理");
                Set<Label> seen = new HashSet<>();
                for (var e : code) {
                    if (e instanceof LabelTarget label) seen.add(label.label());
                    if (!(e instanceof Instruction insn)) continue;
                    if (insn instanceof LoadInstruction || insn instanceof StoreInstruction || insn instanceof ReturnInstruction) continue;
                    if (insn instanceof ConstantInstruction c && (c.constantValue() instanceof String || c.constantValue() instanceof Integer)) continue;
                    if (insn instanceof BranchInstruction b && !seen.contains(b.target())) continue;
                    if (insn instanceof InvokeDynamicInstruction d && MessageCode.plainText(d)) continue;
                    if (insn instanceof InvokeInstruction invoke) {
                        String op = invoke.owner().asInternalName() + "." + invoke.name().stringValue() + invoke.type().stringValue();
                        if (init && op.equals("java/lang/Object.<init>()V")) continue;
                        if (op.equals("java/lang/String.concat(Ljava/lang/String;)Ljava/lang/String;")
                                || op.equals("java/lang/Integer.toString(I)Ljava/lang/String;")) continue;
                    }
                    throw new IllegalArgumentException("辅助类存在非文字操作 " + type);
                }
                used |= needed.remove(type + "." + name + desc);
            }
            require(used, "辅助类未被入口直接使用");
        }
        require(needed.isEmpty(), "缺少已引用的辅助方法");
    }
}
