package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.network.TravelPriority;

public final class TravelPriorityCheck {
    public static void main(String[] args) {
        var memory = new TravelPriority();
        var queue = new TravelPriority();
        int checked = 0;
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
            if (x == 0 && z == 0) continue;
            memory.sample(2 * x, 2 * z);
            queue.freeze(memory);
            require(!queue.turnedTo(memory));
            require(queue.onRoute(2 * x, 2 * z));
            require(!queue.onRoute(-3 * x, -3 * z));
            require(!queue.besideRoute(12 * x, 12 * z));
            memory.sample(-2 * z, 2 * x);
            require(queue.turnedTo(memory));
            long before = queue.rank(3 * x, 3 * z);
            require(before < queue.rank(-3 * x, -3 * z));
            memory.sample(-2 * x, -2 * z);
            require(before == queue.rank(3 * x, 3 * z));
            queue.freeze(memory);
            require(before == queue.rank(-3 * x, -3 * z) && before < queue.rank(3 * x, 3 * z));
            for (int dx = -32; dx <= 32; ++dx) for (int dz = -32; dz <= 32; ++dz) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) > 1) require(queue.rank(dx, dz) > queue.rank(1, 1));
                checked++;
            }
        }
        for (double speed : new double[]{0.1, 1000, Double.NaN}) {
            queue.sample(speed, 0);
            require(queue.rank(-3, 0) == queue.rank(3, 0));
            require(!queue.onRoute(0, 0) && !queue.besideRoute(0, 0));
        }
        for (double burst : new double[]{10.0, 10.9, 14.4, 18.2, 24.0}) {
            queue.sample(burst, 0);
            require(queue.onRoute(4, 0) && queue.rank(4, 0) < queue.rank(-4, 0));
            queue.sample(0, -burst);
            require(queue.onRoute(0, -4) && queue.rank(0, -4) < queue.rank(0, 4));
        }
        System.out.println("TRAVEL_PRIORITY_OK positions=" + checked);
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("travel order");
    }
}
