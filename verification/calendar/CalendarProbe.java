package cn.hotcoco.cocoheart.verify;

import java.util.Set;
import java.util.TreeSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 旧服调用真实日历放置逻辑。新版试验只观察。 */
public final class CalendarProbe extends JavaPlugin {
    private static final BlockPos ROOT = new BlockPos(8, 66, 8);
    private static final BlockPos BARREL = new BlockPos(10, 66, 6);
    private static final boolean ITEM_ONLY = Boolean.getBoolean("probe.onlyItems");
    private static final String KEY = "hotcocodaily:calendar";

    static void require(boolean value, String reason) {
        if (!value) throw new IllegalStateException(reason);
    }

    @Override public void onEnable() {
        var world = Bukkit.getWorld("cocoheart_trial_calendar");
        String phase = System.getProperty("probe.phase", "");
        require(world != null && world.getName().equals("cocoheart_trial_calendar"), "test world name");
        require(Bukkit.getIp().equals("127.0.0.1"), "loopback required");
        require(Bukkit.hasWhitelist(), "test whitelist required");
        require(Set.of("seed", "read-old", "rewrite", "again").contains(phase), "missing test phase");
        var level = ((CraftWorld) world).getHandle();
        Bukkit.getRegionScheduler().execute(this, world, 0, 0, () -> {
            var item = BuiltInRegistries.ITEM.getValue(Identifier.parse(KEY));
            var block = BuiltInRegistries.BLOCK.getValue(Identifier.parse(KEY));
            boolean registered = item != null && block != null && item != Items.AIR && block != Blocks.AIR;
            getLogger().info("CALENDAR_REGISTRY " + phase + " registered=" + registered);
            if (phase.equals("seed")) {
                require(registered, "legacy block or item unavailable");
                if (!ITEM_ONLY) {
                    level.setBlockAndUpdate(ROOT.below(), Blocks.STONE.defaultBlockState());
                    var state = block.defaultBlockState();
                    level.setBlock(ROOT, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                    block.setPlacedBy(level, ROOT, state, null, new ItemStack(item));
                }
                level.setBlockAndUpdate(BARREL, Blocks.BARREL.defaultBlockState());
                var container = (Container) level.getBlockEntity(BARREL);
                container.setItem(6, new ItemStack(item, 7));
                container.setItem(15, new ItemStack(Items.EMERALD, 23));
                container.setChanged();
            }
            // 让一块无关方块经历正常存盘，检查旧方块是否会在重写整个区块时消失。
            if (phase.equals("rewrite")) level.setBlockAndUpdate(ROOT.offset(3, 0, 1), Blocks.STONE.defaultBlockState());
            Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, task -> {
                int parts = 0;
                java.util.Set<String> states = new TreeSet<>();
                for (int y = 0; y < 4; y++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            var actual = level.getBlockState(ROOT.offset(dx, y, dz));
                            if (KEY.equals(BuiltInRegistries.BLOCK.getKey(actual.getBlock()).toString())) {
                                parts++;
                                states.add(actual.toString());
                            }
                        }
                    }
                }
                var entity = level.getBlockEntity(BARREL);
                int count = -1;
                int marker = -1;
                int other = 0;
                if (entity instanceof Container inventory) {
                    var slot = inventory.getItem(6);
                    count = slot.isEmpty() ? 0 : KEY.equals(BuiltInRegistries.ITEM.getKey(slot.getItem()).toString()) ? slot.getCount() : -2;
                    var control = inventory.getItem(15);
                    marker = control.is(Items.EMERALD) ? control.getCount() : 0;
                    for (int i = 0; i < inventory.getContainerSize(); i++) {
                        if (i != 6 && i != 15 && !inventory.getItem(i).isEmpty()) other++;
                    }
                }
                getLogger().info("CALENDAR_OBSERVED " + phase + " cells=" + parts + " states=" + states.size()
                        + " slot6=" + count + " slot15=" + marker + " extra=" + other);
                if (phase.equals("seed") || phase.equals("read-old")) {
                    int expected = ITEM_ONLY ? 0 : 10;
                    require(registered && parts == expected && states.size() == expected
                            && count == 7 && marker == 23 && other == 0, "legacy calendar");
                }
                getLogger().info("CALENDAR_DONE " + phase);
            }, 12);
        });
    }
}
