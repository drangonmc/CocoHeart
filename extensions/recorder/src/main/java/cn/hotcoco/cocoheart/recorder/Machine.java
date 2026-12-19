package cn.hotcoco.cocoheart.recorder;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.util.function.ToLongFunction;
import java.lang.management.GarbageCollectorMXBean;

/** 文件写入线程采集进程读数。-1 代表平台未提供，不能填作零。 */
final class Machine {
    private Machine() {}

    private static long collectors(ToLongFunction<GarbageCollectorMXBean> read) {
        long total = 0;
        var beans = ManagementFactory.getGarbageCollectorMXBeans();
        if (beans.isEmpty()) return -1;
        for (var bean : beans) {
            long value = read.applyAsLong(bean);
            if (value < 0) return -1;
            total += value;
        }
        return total;
    }

    static String readings() {
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long direct = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class).stream()
                .filter(b -> "direct".equals(b.getName())).mapToLong(BufferPoolMXBean::getMemoryUsed).findFirst().orElse(-1);
        var os = ManagementFactory.getOperatingSystemMXBean();
        long cpu = os instanceof com.sun.management.OperatingSystemMXBean system ? system.getProcessCpuTime() : -1;
        long files = os instanceof com.sun.management.UnixOperatingSystemMXBean unix ? unix.getOpenFileDescriptorCount() : -1;
        return "\t" + heap.getUsed() + "\t" + heap.getMax() + "\t" + direct + "\t"
                + ManagementFactory.getThreadMXBean().getThreadCount() + "\t" + files + "\t" + cpu + "\t"
                + collectors(GarbageCollectorMXBean::getCollectionCount) + "\t"
                + collectors(GarbageCollectorMXBean::getCollectionTime);
    }
}
