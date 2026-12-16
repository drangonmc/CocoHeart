package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.ServerBuildInfo;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** 仅使用公开的插件接口。同一份类分别装入传统描述和 Paper 描述的插件。 */
public final class ApiTrial extends JavaPlugin implements Listener {
    private String probe;

    @Override
    public void onEnable() {
        probe = System.getProperty("cocoheart.regionTrial", "");
        if (!"127.0.0.1".equals(Bukkit.getIp()) || !(probe.equals("api") || probe.equals("paperapi"))
                || !Bukkit.getWorlds().getFirst().getName().equals("cocoheart_trial_" + probe)) {
            throw new IllegalStateException("isolated test only");
        }
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onLoad(ServerLoadEvent event) {
        var info = ServerBuildInfo.buildInfo();
        var folia = Key.key("papermc", "folia");
        var own = Key.key("hotcoco", "cocoheart");
        boolean detected = info.isBrandCompatible(folia);
        boolean spigot = getServer().spigot().getSpigotConfig() != null;
        boolean identity = info.isBrandCompatible(info.brandId()) && !info.isBrandCompatible(Key.key("test", "other"))
                && (info.brandId().equals(own) && info.brandName().equals("CocoHeart")
                || info.brandId().equals(folia) && info.brandName().equals("Folia") && !info.isBrandCompatible(own));
        // 对照官方 Folia 的返回值。不能让仅支持单线程 Paper 的插件误以为运行环境相同。
        boolean paper = info.isBrandCompatible(ServerBuildInfo.BRAND_PAPER_ID);
        var world = Bukkit.getWorlds().getFirst();
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            boolean global = Bukkit.isGlobalTickThread();
            world.setChunkForceLoaded(0, 0, true);
            Bukkit.getRegionScheduler().runDelayed(this, world, 0, 0, task -> {
                var chunk = world.getChunkAt(0, 0);
                var key = new NamespacedKey(this, "test");
                var data = chunk.getPersistentDataContainer();
                data.set(key, PersistentDataType.INTEGER, 17);
                boolean stored = Integer.valueOf(17).equals(data.get(key, PersistentDataType.INTEGER));
                data.remove(key);
                boolean region = Bukkit.isOwnedByCurrentRegion(world, 0, 0);
                boolean pass = detected && identity && !paper && spigot && global && region && stored;
                getLogger().info("WORLD_TRIAL_DONE " + probe + " " + (pass ? "PASS" : "FAIL")
                        + " brand=" + info.brandId() + " folia=" + detected + " paper=" + paper
                        + " identity=" + identity + " spigot=" + spigot + " global=" + global
                        + " region=" + region + " data=" + stored);
            }, 10);
        }, 6);
    }
}
