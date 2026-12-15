package cn.hotcoco.cocoheart.verify;

import java.lang.management.ManagementFactory;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 只量暂存一次真实熔炉的成本，另验配方数量改变和清空后的内容。 */
public final class FurnaceTrial extends JavaPlugin {
    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        if (!world.getName().equals("cocoheart_trial_furnace") || !"127.0.0.1".equals(Bukkit.getIp())) {
            throw new IllegalStateException("isolated test only");
        }
        Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, tick -> {
            try {
                check(((CraftWorld) world).getHandle());
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }, 24);
    }

    @SuppressWarnings("unchecked")
    private void check(ServerLevel level) throws ReflectiveOperationException {
        var pos = new BlockPos(8, 81, 8);
        level.setBlock(pos, Blocks.FURNACE.defaultBlockState(), 2);
        var furnace = (AbstractFurnaceBlockEntity) level.getBlockEntity(pos);
        for (int i = 0; i < 400; ++i) {
            furnace.recipesUsed.put(ResourceKey.create(Registries.RECIPE, Identifier.parse("trial:kind_" + i)), i + 1);
        }
        var cl = Class.forName("cn.hotcoco.cocoheart.items.ItemHandoffs$Change");
        var constructor = cl.getDeclaredConstructor(ServerLevel.class);
        var capture = cl.getDeclaredMethod("container", Container.class);
        var updates = cl.getDeclaredField("updates");
        constructor.setAccessible(true);
        capture.setAccessible(true);
        updates.setAccessible(true);
        var sample = constructor.newInstance(level);
        var bean = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long before = 0, used = 0;
        int reuse = 0;
        net.minecraft.nbt.Tag previous = null;
        for (int step = -12; step < 202; ++step) {
            if (step == 0) before = bean.getCurrentThreadAllocatedBytes();
            if (step == 200) {
                used = bean.getCurrentThreadAllocatedBytes() - before;
                furnace.recipesUsed.put(ResourceKey.create(Registries.RECIPE, Identifier.parse("trial:kind_1")), 88);
            }
            if (step == 201) furnace.recipesUsed.clear();
            furnace.setItem(0, new ItemStack(Items.IRON_ORE, (step & 1) + 1));
            capture.invoke(sample, furnace);
            var map = (Map<String, CompoundTag>) updates.get(sample);
            var saved = map.values().iterator().next().getCompound("Edits").orElseThrow()
                    .getCompound(Long.toString(pos.asLong())).orElseThrow();
            var recipes = saved.getCompound("RecipesUsed").orElseThrow();
            if (step >= 0 && step < 200 && previous == recipes) reuse++;
            previous = recipes;
            var stack = saved.getListOrEmpty("Items").getCompound(0).orElseThrow();
            if (stack.getIntOr("count", 1) != (step & 1) + 1 || (step == 201 ? !recipes.isEmpty()
                    : recipes.getIntOr("trial:kind_1", -1) != (step == 200 ? 88 : 2))) {
                throw new IllegalStateException("stale furnace at " + step);
            }
        }
        getLogger().info("WORLD_TRIAL_DONE furnace " + (reuse > 0 ? "PASS" : "FAIL")
                + " samples=200 entries=400 reused=" + reuse + " bytes=" + used);
    }
}
