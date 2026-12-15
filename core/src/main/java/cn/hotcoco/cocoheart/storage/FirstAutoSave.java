package cn.hotcoco.cocoheart.storage;

/** 同一文件内按相邻的 8×8 小组分批。只提前首次检查，不推迟应保存的时刻。 */
public final class FirstAutoSave {
    private FirstAutoSave() {}

    public static int advance(long period, int chunkX, int chunkZ) {
        if (period < 10) return 0;
        int maximum = (int) Math.min(15L, period / 10L);
        // 一个地区文件最多分成十六批，既不让整个大基地挤在同一刻，也不拆成逐格写入。
        int group = ((chunkX & 31) >> 3) + 4 * ((chunkZ & 31) >> 3);
        int file = 31 * (chunkX >> 5) + (chunkZ >> 5);
        return Math.floorMod(file + group, maximum + 1);
    }
}
