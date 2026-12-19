package cn.hotcoco.cocoheart.verify;

import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 仅在分目录导入演练中给两个维度放不同物品，迁移和重开时只读。 */
public final class ImportTrial extends JavaPlugin {
    @Override
    public void onEnable() {
        String phase = System.getProperty("cocoheart.importTrial", "");
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !Set.of("seed", "migrate", "again").contains(phase)
                || !"cocoheart_trial_import".equals(Bukkit.getWorlds().getFirst().getName())) {
            throw new IllegalStateException("expected isolated import trial");
        }
        for (var world : Bukkit.getWorlds()) {
            boolean nether = world.getEnvironment() == World.Environment.NETHER;
            if (!nether && world.getEnvironment() != World.Environment.THE_END) continue;
            int x = nether ? 4 : 5;
            int slot = nether ? 2 : 21;
            var expected = new ItemStack(nether ? Material.EMERALD : Material.DIAMOND, nether ? 17 : 29);
            Bukkit.getRegionScheduler().execute(this, world, 0, 0, () -> {
                var block = world.getBlockAt(x, 150, 7);
                if (phase.equals("seed")) {
                    if (!block.isEmpty()) throw new IllegalStateException("occupied test location");
                    block.setType(Material.BARREL, false);
                    ((Barrel) block.getState()).getInventory().setItem(slot, expected.clone());
                }
                if (!(block.getState() instanceof Barrel barrel)) throw new IllegalStateException("missing barrel");
                var inventory = barrel.getInventory();
                for (int i = 0; i < inventory.getSize(); i++) {
                    var item = inventory.getItem(i);
                    if (i == slot ? !expected.equals(item) : item != null && !item.isEmpty()) {
                        throw new IllegalStateException("wrong slot " + i);
                    }
                }
                getLogger().info("IMPORT_BARREL " + world.getEnvironment().name() + " " + slot + " " + expected.getAmount());
            });
        }
    }
}
