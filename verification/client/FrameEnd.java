package cn.hotcoco.cocoheart.verify;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;

/** 仅本机测量客户端的游戏世界绘制末尾。既不重写客户端文件也不随核心加载。 */
public final class FrameEnd implements ClassFileTransformer {
    public static void premain(String args, Instrumentation instrumentation) {
        if (!Files.isRegularFile(Path.of("frame-check.trial"))) throw new IllegalStateException("test directory only");
        instrumentation.addTransformer(new FrameEnd());
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain protection, byte[] bytes) {
        var classes = ClassFile.of();
        if ("net/minecraft/client/renderer/LevelRenderer".equals(name)) {
            return classes.transformClass(classes.parse(bytes), ClassTransform.transformingMethodBodies(
                    m -> m.methodName().equalsString("extractSectionDrawGroups"),
                    (code, element) -> {
                        // 26.3 仅为当前帧中确实有可画内容的区段读取可见度。保留原参数和结果。
                        if (element instanceof InvokeInstruction call && call.name().equalsString("getVisibility")
                                && call.type().equalsString("(JJ)F") && call.owner().asInternalName().equals(
                                "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection")) {
                            code.invokestatic(ClassDesc.of("cn.hotcoco.cocoheart.verify.FramePixels"), "submitted",
                                    MethodTypeDesc.ofDescriptor("(L" + call.owner().asInternalName() + ";JJ)F"));
                        } else code.with(element);
                    }));
        }
        if (!"net/minecraft/client/renderer/GameRenderer".equals(name)) return null;
        return classes.transformClass(classes.parse(bytes), ClassTransform.transformingMethodBodies(
                m -> m.methodName().equalsString("renderLevel") && m.methodType().equalsString("()V"),
                (code, element) -> {
                    if (element instanceof InvokeInstruction draw && draw.name().equalsString("render")
                            && draw.owner().asInternalName().equals("net/minecraft/client/renderer/LevelRenderer")) {
                        code.invokestatic(ClassDesc.of("cn.hotcoco.cocoheart.verify.FramePixels"), "reset",
                                MethodTypeDesc.ofDescriptor("()V"));
                    }
                    code.with(element);
                    // 世界刚画完，尚未画手、物品和三维界面。取样点由声明类和方法名共同限定。
                    if (element instanceof InvokeInstruction call && call.name().equalsString("render")
                            && call.owner().asInternalName().equals("net/minecraft/client/renderer/LevelRenderer")) {
                        code.invokestatic(ClassDesc.of("cn.hotcoco.cocoheart.verify.FramePixels"), "capture",
                                MethodTypeDesc.ofDescriptor("()V"));
                    }
                }));
    }
}
