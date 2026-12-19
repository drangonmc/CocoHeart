package cn.hotcoco.cocoheart.verify;

import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 仅用于脚本新建的空白测试世界。读回时禁止补放缺失物品。 */
public final class StorageCheck extends JavaPlugin {
    private static final int SLOT = 13;
    private static final int COUNT = 23;

    @Override
    public void onEnable() {
        String operation = System.getProperty("cocoheart.trial", "");
        if (!operation.equals("write") && !operation.equals("read")) {
            throw new IllegalStateException("请通过隔离测试脚本启动");
        }
        // 旧服的世界列表可能把下界排在第一位。此处只验主世界，不能在另一个维度放标记。
        World world = getServer().getWorld(org.bukkit.NamespacedKey.minecraft("overworld"));
        if (world == null || world.getEnvironment() != World.Environment.NORMAL
                || !world.getName().startsWith("cocoheart_trial_")) {
            throw new IllegalStateException("拒绝操作非测试世界");
        }
        // 读写均由方块所在的地区执行，避免在服务器刚启动时从外部改动世界。
        getServer().getRegionScheduler().execute(this, world, 0, 0, () -> {
            if (operation.equals("write")) {
                writeMarkers(world);
            }
            verifyMarkers(world);
            getLogger().info("COCOHEART_STORAGE_OK " + operation + " " + world.getUID());
        });
    }

    private void writeMarkers(World world) {
        var marker = world.getBlockAt(3, 120, 3);
        var container = world.getBlockAt(4, 120, 3);
        if (!marker.isEmpty() || !container.isEmpty()) {
            throw new IllegalStateException("标记位置已有方块，停止写入");
        }
        marker.setType(Material.DIAMOND_BLOCK, false);
        container.setType(Material.BARREL, false);
        var barrel = (Barrel) container.getState();
        barrel.getInventory().setItem(SLOT, new ItemStack(Material.EMERALD, COUNT));
    }

    private void verifyMarkers(World world) {
        if (world.getBlockAt(3, 120, 3).getType() != Material.DIAMOND_BLOCK
                || !(world.getBlockAt(4, 120, 3).getState() instanceof Barrel barrel)) {
            throw new IllegalStateException("钻石块或木桶不见了");
        }
        var inventory = barrel.getInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            var item = inventory.getItem(slot);
            if (slot == SLOT) {
                if (item == null || item.getType() != Material.EMERALD || item.getAmount() != COUNT) {
                    throw new IllegalStateException("指定格的绿宝石与写入时不同");
                }
            } else if (item != null && !item.getType().isAir()) {
                throw new IllegalStateException("额外物品出现在第 " + (slot + 1) + " 格");
            }
        }
    }
}
