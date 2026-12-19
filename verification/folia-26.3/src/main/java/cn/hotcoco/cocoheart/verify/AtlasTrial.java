package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import io.papermc.paper.threadedregions.TickRegionScheduler;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

public final class AtlasTrial extends JavaPlugin {
    private final Set<Long> owners = ConcurrentHashMap.newKeySet();
    private final Set<Integer> ids = ConcurrentHashMap.newKeySet();
    private final AtomicInteger complete = new AtomicInteger();

    @Override
    public void onEnable() {
        var world = Bukkit.getWorlds().getFirst();
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !"cocoheart_trial_atlas".equals(world.getName())) {
            throw new IllegalStateException("isolated world only");
        }
        boolean read = Files.exists(Path.of("read.trial"));
        for (int col : new int[]{-96, 96}) {
            Bukkit.getGlobalRegionScheduler().runDelayed(this, job -> {
                world.setChunkForceLoaded(col, 0, true);
                Bukkit.getRegionScheduler().runDelayed(this, world, col, 0, task -> {
                    if (!Bukkit.isOwnedByCurrentRegion(world, col, 0) || !owners.add(TickRegionScheduler.getCurrentRegion().id)) {
                        throw new IllegalStateException("expected two owners");
                    }
                    var level = ((CraftWorld) world).getHandle();
                    for (int i = 0; i < 4; i++) {
                        if (read) {
                            int number = i + (col > 0 ? 4 : 0);
                            var data = level.getMapData(new MapId(number));
                            if (data == null || data.colors[130] != (byte)(8+number)
                                    || data.colors[16383] != (byte)(64+number)) throw new IllegalStateException("lost map " + number);
                        } else {
                            var id = level.getFreeMapId();
                            if (!ids.add(id.id()) || id.id() > 7) throw new IllegalStateException("duplicate id");
                            var map = MapItemSavedData.createFresh(col * 16, 0, (byte)0, false, false, level.dimension());
                            map.setColor(2, 1, (byte)(8+id.id()));
                            map.setColor(127, 127, (byte)(64+id.id()));
                            level.setMapData(id, map);
                        }
                    }
                    if (complete.incrementAndGet() == 2) {
                        if (read && level.getFreeMapId().id() != 8) throw new IllegalStateException("next id");
                        getLogger().info("ATLAS_DONE " + (read ? "eight-restored next=8" : "created=8"));
                    }
                }, 12);
            }, 5);
        }
    }
}
