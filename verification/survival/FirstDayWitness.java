package cn.hotcoco.cocoheart.verify;

import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Chest;
import org.bukkit.block.Furnace;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 首次仅在新空地摆放四柱原料。其后只观察游戏事件和物品，不发装备或改背包。 */
public final class FirstDayWitness extends JavaPlugin implements Listener {
    private String phase;
    private int x, y, z;
    private int joins;

    @Override public void onEnable() {
        phase = System.getProperty("play.phase", "");
        require(List.of("play", "return", "restore").contains(phase)
                && "127.0.0.1".equals(Bukkit.getIp()) && Bukkit.hasWhitelist()
                && !Bukkit.getOnlineMode() && Bukkit.getWorld("cocoheart_trial_day") != null, "isolation");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private void mark(String value) {
        getLogger().info("DAY " + phase + " " + System.currentTimeMillis() + " " + value);
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        var p = event.getPlayer();
        require(++joins == 1 && !p.isOp() && "CocoStart".equals(p.getName())
                && p.getGameMode() == GameMode.SURVIVAL && Bukkit.isOwnedByCurrentRegion(p), "ordinary survival only");
        var at = p.getLocation();
        x = at.getBlockX();
        y = at.getBlockY();
        z = at.getBlockZ();
        if (phase.equals("play")) {
            require(!p.hasPlayedBefore() && p.getInventory().isEmpty() && p.getEnderChest().isEmpty(), "new player");
            column(p, 0, -3, 4, Material.OAK_LOG);
            column(p, -3, 0, 3, Material.OAK_LOG);
            column(p, 3, 0, 4, Material.STONE);
            column(p, 0, 3, 4, Material.STONE);
        }
        mark("join " + x + " " + y + " " + z);
    }

    private void column(Player p, int dx, int dz, int count, Material material) {
        var world = p.getWorld();
        require(Bukkit.isOwnedByCurrentRegion(world, (x + dx) >> 4, (z + dz) >> 4), "other region");
        for (int i = 0; i < count; i++) {
            var block = world.getBlockAt(x + dx, y + i, z + dz);
            require(block.isEmpty(), "test site is not empty");
            block.setType(material, false);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void broken(BlockBreakEvent event) { mark("break " + event.getBlock().getType()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void placed(BlockPlaceEvent event) { mark("place " + event.getBlock().getType()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void craft(CraftItemEvent event) { mark("craft " + event.getRecipe().getResult().getType()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void open(InventoryOpenEvent event) { mark("open " + event.getInventory().getType()); }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void smelt(FurnaceSmeltEvent event) {
        if (event.getResult().getType() == Material.CHARCOAL) mark("smelt CHARCOAL");
    }

    @EventHandler public void quit(PlayerQuitEvent event) {
        var player = event.getPlayer();
        var at = player.getLocation();
        int dx = at.getBlockX() - x, dy = at.getBlockY() - y, dz = at.getBlockZ() - z;
        mark("quit " + dx + " " + dy + " " + dz);
        require(dx == 0 && dy == 0 && dz == 0 && Bukkit.isOwnedByCurrentRegion(player), "exit location");
        checkHome(player);
        checkTools(player);
        mark("stock chest=2 furnace=0 planks=1 sticks=2 pick=1");
    }

    private void checkHome(Player player) {
        var w = player.getWorld();
        if (w.getBlockAt(x, y, z - 1).getType() != Material.CRAFTING_TABLE
                || !(w.getBlockAt(x + 1, y, z).getState() instanceof Furnace oven)
                || !(w.getBlockAt(x - 1, y, z).getState() instanceof Chest chest)) {
            throw new IllegalStateException("missing workbench, chest or furnace");
        }
        var expected = new ItemStack(Material.CHARCOAL, 2);
        var box = chest.getBlockInventory();
        require(expected.equals(box.getItem(0)), "first chest slot");
        require(oven.getInventory().isEmpty(), "furnace slots");
        for (int i = 1; i < box.getSize(); i++) require(empty(box.getItem(i)), "extra chest slot " + i);
    }

    private static void checkTools(Player player) {
        int planks = 0, sticks = 0, tools = 0;
        for (var item : player.getInventory().getContents()) {
            if (empty(item)) continue;
            if (item.getType() == Material.OAK_PLANKS) planks += item.getAmount();
            else if (item.getType() == Material.STICK) sticks += item.getAmount();
            else if (item.getType() == Material.WOODEN_PICKAXE) tools += item.getAmount();
            else throw new IllegalStateException("unexpected item " + item.getType());
        }
        require(planks == 1 && sticks == 2 && tools == 1 && player.getItemOnCursor().isEmpty(), "tools or cursor");
    }

    private static boolean empty(ItemStack item) { return item == null || item.isEmpty(); }
    private static void require(boolean ok, String name) {
        if (!ok) throw new IllegalStateException("First day " + name);
    }
}
