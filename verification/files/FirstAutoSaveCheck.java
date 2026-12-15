package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.storage.FirstAutoSave;
import java.util.HashSet;

public final class FirstAutoSaveCheck {
    public static void main(String[] args) {
        int checked = 0;
        for (long period : new long[]{Long.MIN_VALUE, -1, 0, 1, 9, 10, 19, 80, 200, 6000, Long.MAX_VALUE}) {
            var slots = new HashSet<Integer>();
            for (int file = -64; file <= 64; file++) {
                int x = file * 32;
                int z = -file * 32;
                int skew = FirstAutoSave.advance(period, x, z);
                require(skew >= 0 && skew <= 15 && skew <= Math.max(0L, period / 10L));
                if (period < 10) require(skew == 0);
                for (int i = 0; i < 32; i++) {
                    require(FirstAutoSave.advance(period, x + i, z + 31 - i) == skew);
                    checked++;
                }
                slots.add(FirstAutoSave.advance(period, x, 0));
            }
            if (period == 80 || period == 6000) require(slots.size() == 1 + Math.min(15L, period / 10L));
            int edge = FirstAutoSave.advance(period, Integer.MIN_VALUE, Integer.MAX_VALUE);
            require(edge >= 0 && edge <= 15);
        }
        System.out.println("FIRST_SAVE_OK cases=" + checked);
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("wrong first autosave window");
    }
}
