package cn.hotcoco.cocoheart.verify;

import com.destroystokyo.paper.event.entity.ExperienceOrbMergeEvent;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** 实际加入世界，在一个地区内只推进发起方一次，避免下一次合法合并掩盖第一次的结果。 */
public final class MergeTrial extends JavaPlugin implements Listener {
    private static final UUID CLAIM = new UUID(123, 456);
    private enum Edit { NORMAL, CANCEL, REMOVE_SOURCE, REMOVE_TARGET, REPLACE, CLAIM, CAP, PRIVATE, VALUE }
    private Edit edit;
    private ServerLevel level;
    private int callbacks;
    private int checks;
    private int failures;

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !world.getName().equals("cocoheart_trial_merge")) {
            throw new IllegalStateException("expected isolated merge trial");
        }
        level = ((CraftWorld) world).getHandle();
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, ignored -> {
            world.setChunkForceLoaded(24, 96, true);
            Bukkit.getRegionScheduler().runDelayed(this, world, 24, 96, task -> runCases(), 15);
        }, 3);
    }

    @EventHandler
    public void item(ItemMergeEvent event) {
        if (edit == null) {
            return;
        }
        callbacks++;
        switch (edit) {
            case CANCEL -> event.setCancelled(true);
            case REMOVE_SOURCE -> event.getEntity().remove();
            case REMOVE_TARGET -> event.getTarget().remove();
            case REPLACE -> event.getTarget().setItemStack(new org.bukkit.inventory.ItemStack(Material.EMERALD, 3));
            case CLAIM -> event.getEntity().setOwner(CLAIM);
            default -> { }
        }
    }

    @EventHandler
    public void orb(ExperienceOrbMergeEvent event) {
        if (edit == null) {
            return;
        }
        callbacks++;
        switch (edit) {
            case CANCEL -> event.setCancelled(true);
            case REMOVE_SOURCE -> event.getMergeSource().remove();
            case REMOVE_TARGET -> event.getMergeTarget().remove();
            case VALUE -> event.getMergeSource().setExperience(7);
            default -> { }
        }
    }

    private void runCases() {
        level.getChunk(24, 96);
        for (var action : new Edit[]{Edit.NORMAL, Edit.CANCEL, Edit.REMOVE_SOURCE, Edit.REMOVE_TARGET,
                Edit.REPLACE, Edit.CLAIM, Edit.CAP, Edit.PRIVATE}) {
            itemCase(action);
        }
        for (var action : new Edit[]{Edit.NORMAL, Edit.CANCEL, Edit.REMOVE_SOURCE, Edit.REMOVE_TARGET, Edit.VALUE}) {
            orbCase(action, false);
        }
        for (var action : new Edit[]{Edit.NORMAL, Edit.CANCEL, Edit.REMOVE_SOURCE}) {
            orbCase(action, true);
        }
        getLogger().info("WORLD_TRIAL_DONE merge " + (failures == 0 ? "PASS" : "FAIL")
                + " checks=" + checks + " failures=" + failures);
    }

    private void itemCase(Edit action) {
        var source = item(5);
        var target = item(action == Edit.CAP ? 60 : 11);
        if (action == Edit.PRIVATE) {
            source.setTarget(CLAIM);
        }
        edit = action;
        source.tickCount = 40;
        source.tick();
        boolean blocked = action == Edit.CAP || action == Edit.PRIVATE;
        int left = source.isRemoved() ? 0 : source.getItem().getCount();
        int right = target.isRemoved() ? 0 : target.getItem().getCount();
        boolean correct = left == (action == Edit.NORMAL || action == Edit.REMOVE_SOURCE ? 0 : 5)
                && right == switch (action) {
                    case NORMAL -> 16;
                    case REMOVE_TARGET -> 0;
                    case REPLACE -> 3;
                    case CAP -> 60;
                    default -> 11;
                };
        correct &= right == 0 || target.getItem().is(action == Edit.REPLACE ? Items.EMERALD : Items.DIAMOND);
        correct &= left == 0 || source.getItem().is(Items.DIAMOND);
        correct &= action != Edit.CLAIM && action != Edit.PRIVATE || CLAIM.equals(source.target);
        record("item", blocked ? 0 : 1, correct, left, right);
        if (!source.isRemoved()) source.discard();
        if (!target.isRemoved()) target.discard();
    }

    private ItemEntity item(int count) {
        var drop = new ItemEntity(level, 392.5, 75, 1544.5, new ItemStack(Items.DIAMOND, count));
        drop.setDeltaMovement(Vec3.ZERO);
        if (!level.addFreshEntity(drop)) {
            throw new IllegalStateException("item spawn failed");
        }
        return drop;
    }

    private void orbCase(Edit action, boolean spawn) {
        // 常规合并使用不同份数，避开另一个仅在生成时起作用的合并开关。
        var source = orb(spawn ? 1 : 2);
        edit = action;
        var target = orb(1);
        if (!spawn) {
            target.tickCount = 1;
            target.tick();
        }
        int left = source.isRemoved() ? 0 : source.count * source.getValue();
        int right = target.isRemoved() ? 0 : target.count * target.getValue();
        int sourceValue = spawn ? 3 : 6;
        boolean correct = left == switch (action) {
            case NORMAL, REMOVE_SOURCE -> 0;
            case VALUE -> 14;
            default -> sourceValue;
        } && right == switch (action) {
            case NORMAL -> sourceValue + 3;
            case REMOVE_TARGET -> 0;
            default -> 3;
        };
        record(spawn ? "spawn" : "orb", 1, correct, left, right);
        if (!source.isRemoved()) source.discard();
        if (!target.isRemoved()) target.discard();
    }

    private ExperienceOrb orb(int count) {
        var orb = new ExperienceOrb(level, 392.5, 75, 1544.5, 3, null, null, null);
        orb.count = count;
        orb.setDeltaMovement(Vec3.ZERO);
        if (!level.addFreshEntity(orb)) {
            throw new IllegalStateException("orb spawn failed");
        }
        return orb;
    }

    private void record(String type, int expected, boolean correct, int left, int right) {
        if (callbacks != expected) {
            throw new IllegalStateException(type + " " + edit + " unexpected events=" + callbacks);
        }
        if (!correct) failures++;
        checks++;
        getLogger().info("WORLD_TRIAL " + type + " " + edit + " source=" + left + " target=" + right + " ok=" + correct);
        edit = null;
        callbacks = 0;
    }
}
