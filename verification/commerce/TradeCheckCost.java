package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.items.TradeGuard;
import cn.hotcoco.cocoheart.items.TradeState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;

/** 独立临时目录的交易核对开销。没有参与游戏调度，不能推断真实高峰。 */
public final class TradeCheckCost {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory(Path.of(args[0]), "cost-");
        Path dir = Files.createDirectories(root.resolve("players/data"));
        Files.createDirectory(root.resolve("cocoheart-trade-checks"));
        String id = UUID.randomUUID().toString();
        var state = new CompoundTag();
        state.putString("book/" + UUID.randomUUID(), UUID.randomUUID().toString());
        var player = new CompoundTag();
        player.put(TradeState.KEY, state);
        Path file = root.resolve("cocoheart-trade-checks").resolve(id + ".nbt");
        long[] changed = new long[16], same = new long[16];
        for (int i = -2; i < changed.length; i++) {
            state.putString("handoff", UUID.randomUUID().toString());
            long start = System.nanoTime();
            TradeGuard.confirm(dir, id, player);
            long written = System.nanoTime();
            var stamp = Files.getLastModifiedTime(file);
            long read = System.nanoTime();
            TradeGuard.confirm(dir, id, player);
            long end = System.nanoTime();
            if (!Files.getLastModifiedTime(file).equals(stamp)) throw new AssertionError("unnecessary rewrite");
            if (i >= 0) {
                changed[i] = written-start;
                same[i] = end-read;
            }
        }
        Arrays.sort(changed);
        Arrays.sort(same);
        System.out.println("COST_OK n=16 changedMedianUs=" + ((changed[7]+changed[8])/2000)
                + " unchangedMedianUs=" + ((same[7]+same[8])/2000) + " maxWriteUs=" + (changed[15]/1000));
    }
}
