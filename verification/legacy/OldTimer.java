package example;

import org.bukkit.plugin.java.JavaPlugin;

public final class OldTimer extends JavaPlugin implements Runnable {
    @Override
    public void onEnable() {
        getServer().getScheduler().runTaskLater(this, this, 1);
    }

    @Override
    public void run() {
        getLogger().info("legacy timer");
    }
}
