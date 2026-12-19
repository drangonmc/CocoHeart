package cn.hotcoco.cocoheart.verify;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import static java.lang.constant.ConstantDescs.*;

/** 只在隔离进程里读合并回调的两端时钟，不调整任何时间或任务。 */
public final class MergeObservation implements ClassFileTransformer {
    private static final String SCHEDULER = "io/papermc/paper/threadedregions/scheduler/FoliaRegionScheduler$Scheduler";

    private static final String REGION = "io/papermc/paper/threadedregions/RegionizedWorldData";

    public static void premain(String args, Instrumentation instrumentation) {
        if (!Files.isRegularFile(Path.of("merge-clock.trial"))) throw new IllegalStateException("test only");
        instrumentation.addTransformer(new MergeObservation());
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain protection, byte[] bytes) {
        boolean world = (REGION + "$1").equals(name);
        if (!world && !(SCHEDULER + "$1").equals(name)) return null;
        String target = world ? REGION : SCHEDULER;
        String field = world ? "redstoneTime" : "tickCount";
        var classes = ClassFile.of();
        return classes.transformClass(classes.parse(bytes), ClassTransform.transformingMethodBodies(
                m -> m.methodName().equalsString("merge") && m.methodType().stringValue().startsWith("(L" + target + ";"),
                new CodeTransform() {
                    @Override public void accept(CodeBuilder builder, CodeElement element) { builder.with(element); }
                    @Override public void atStart(CodeBuilder b) {
                        ClassDesc clock = ClassDesc.of(target.replace('/', '.'));
                        ClassDesc output = ClassDesc.of("java.io.PrintStream");
                        ClassDesc strings = ClassDesc.of("java.lang.StringBuilder");
                        ClassDesc system = ClassDesc.of("java.lang.System");
                        var appendText = MethodTypeDesc.of(strings, CD_String);
                        var appendLong = MethodTypeDesc.of(strings, CD_long);
                        b.getstatic(system, "out", output).new_(strings).dup()
                                .invokespecial(strings, "<init>", MethodTypeDesc.of(CD_void))
                                .ldc(world ? "REDSTONE_CLOCK " : "SCHED_CLOCK ").invokevirtual(strings, "append", appendText)
                                .aload(1).getfield(clock, field, CD_long).invokevirtual(strings, "append", appendLong)
                                .ldc(" ").invokevirtual(strings, "append", appendText)
                                .aload(2).getfield(clock, field, CD_long).invokevirtual(strings, "append", appendLong)
                                .ldc(" ").invokevirtual(strings, "append", appendText)
                                .lload(3).invokevirtual(strings, "append", appendLong)
                                .invokevirtual(strings, "toString", MethodTypeDesc.of(CD_String))
                                .invokevirtual(output, "println", MethodTypeDesc.of(CD_void, CD_String));
                    }
                }));
    }
}
