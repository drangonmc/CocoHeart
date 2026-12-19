package cn.hotcoco.cocoheart.verify;

import java.nio.file.Path;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

public final class CheckClosedJournal {
    public static void main(String[] args) throws Exception {
        var data = NbtIo.readCompressed(Path.of(args[0]), NbtAccounter.unlimitedHeap());
        if (!data.getList("Records").orElseThrow().isEmpty()) throw new AssertionError("unfinished transfers");
        System.out.println("JOURNAL_EMPTY");
    }
}
