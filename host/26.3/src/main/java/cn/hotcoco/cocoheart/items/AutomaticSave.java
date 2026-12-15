package cn.hotcoco.cocoheart.items;

import net.minecraft.nbt.CompoundTag;

/** 一块地形最多等一对存档。保留已经复制的内容，活跃漏斗可以继续运行。 */
public final class AutomaticSave {
    private final SaveGroups<CompoundTag> groups;
    private final SaveGroups.Ticket blocks;
    private final SaveGroups.Ticket entities;
    private final boolean delayed;
    private Runnable terrain;
    private Runnable residents;

    AutomaticSave(SaveGroups<CompoundTag> groups, SaveGroups.Ticket blocks, SaveGroups.Ticket entities) {
        this.groups = groups;
        this.blocks = blocks;
        this.entities = entities;
        this.delayed = !ready();
    }

    public boolean ready() {
        boolean terrainReady = groups.covered(blocks);
        boolean residentsReady = groups.covered(entities);
        return terrainReady && residentsReady;
    }

    public String blockStamp() {
        return blocks.stamp();
    }

    public CompoundTag stampEntities(int x, int z, CompoundTag tag) {
        return ItemHandoffs.stampEntities(x, z, tag, entities.stamp());
    }

    public boolean delayed() { return delayed; }
    public void holdTerrain(Runnable write) { terrain = write; }
    public void holdEntities(Runnable write) { residents = write; }

    public void release() {
        if (!ready()) throw new IllegalStateException("Unconfirmed automatic checkpoint");
        if (terrain != null) terrain.run();
        if (residents != null) residents.run();
    }
}
