package cn.hotcoco.cocoheart.items;

import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.world.level.storage.LevelStorageSource;

/** 只对脚本复制的试验区域和交接文件执行候选自带的恢复入口，不允许实体推进或重新上船。 */
public final class CargoReplay {
    public static void main(String[] args) throws Exception {
        SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        var root = Path.of(".").toRealPath();
        if (!root.getFileName().toString().equals("before-ticks") || !Files.isRegularFile(root.resolve("copy.trial")))
            throw new AssertionError("new copy required");
        var source = new LevelStorageSource(root, root.resolve("backups"), null, null);
        try (var storage = source.createAccess("cocoheart_trial_cargo")) {
            new ItemRecovery(storage).recover();
            new ItemRecovery(storage).recover();
        }
        Files.createFile(root.resolve("replayed.trial"));
    }
}
