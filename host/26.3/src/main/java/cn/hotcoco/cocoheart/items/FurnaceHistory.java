package cn.hotcoco.cocoheart.items;

import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.lang.ref.WeakReference;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueOutput;

/** 只在交接时复用相同的配方历史。格子、进度与燃料每次照常写入。 */
public final class FurnaceHistory {
    private record Saved(Reference2IntOpenHashMap<ResourceKey<Recipe<?>>> counts, Tag encoded) {}

    private WeakReference<Saved> cache;
    private ValueOutput reuse;

    public boolean reusing(ValueOutput output) {
        return output == reuse;
    }

    public CompoundTag capture(AbstractFurnaceBlockEntity furnace, TagValueOutput output) {
        var previous = cache == null ? null : cache.get();
        boolean same = previous != null && previous.counts().equals(furnace.recipesUsed);
        if (same) reuse = output;
        try {
            furnace.saveWithFullMetadata(output);
        } finally {
            reuse = null;
        }
        var data = output.buildResult();
        if (same) {
            data.put("RecipesUsed", previous.encoded());
        } else if (!furnace.recipesUsed.isEmpty() && data.contains("RecipesUsed")) {
            cache = new WeakReference<>(new Saved(furnace.recipesUsed.clone(), data.get("RecipesUsed")));
        } else {
            cache = null;
        }
        return data;
    }
}
