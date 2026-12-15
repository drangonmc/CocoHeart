package cn.hotcoco.cocoheart.storage;

/** 同一存档文件的区块共用偏移。只提前首次检查，不推迟应保存的时刻。 */
public final class FirstAutoSave {
    private FirstAutoSave() {}

    public static int advance(long period, int chunkX, int chunkZ) {
        if (period < 10) return 0;
        int maximum = (int) Math.min(15L, period / 10L);
        // 一个地区文件覆盖 32×32 个区块。负坐标也要按向下取整分组。
        int fileX = chunkX >> 5;
        int fileZ = chunkZ >> 5;
        return Math.floorMod(31 * fileX + fileZ, maximum + 1);
    }
}
