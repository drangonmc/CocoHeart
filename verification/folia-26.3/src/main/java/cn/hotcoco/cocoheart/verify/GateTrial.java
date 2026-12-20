package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.event.entity.EntityPortalReadyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EndPortalBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 在源地区直接使用两个传送门方块的 Folia 入口。观测事件时机和取消后的玩家、物品、乘客。 */
public final class GateTrial extends JavaPlugin implements Listener {
    private static final List<String> CASES = List.of("ready", "empty", "nether", "end", "teleport", "cargo",
            "redirect", "final", "normal", "no-create", "nether-allow", "nether-reuse", "ready-change", "stale");
    private World source;
    private Player actor;
    private String scenario;
    private Location start;
    private Location changed;
    private Entity root;
    private UUID passenger;
    private boolean wrong;
    private final List<String> sequence = new ArrayList<>();

    @Override public void onEnable() {
        source = Bukkit.getWorld("cocoheart_trial_gate");
        scenario = System.getProperty("cocoheart.regionTrial", "").replaceFirst("^gate-", "");
        check(source != null && Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist()
                && CASES.contains(scenario), "isolation or scenario");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        actor = event.getPlayer();
        check(actor.getName().equals("CocoTrial"), "test actor");
        actor.setInvulnerable(true);
        actor.setAllowFlight(true);
        actor.setFlying(true);
        actor.getScheduler().runDelayed(this, action -> actor.teleportAsync(new Location(source, 40.5, 90, 8.5))
                .thenAccept(ok -> {
                    check(ok, "trial start");
                    actor.getScheduler().runDelayed(this, later -> begin(), null, 10);
                }), null, 6);
    }

    private void event(String name, Entity traveler) {
        wrong |= !Bukkit.isOwnedByCurrentRegion(traveler) || !traveler.isValid() || traveler.getWorld() != source
                || root != traveler || !start.equals(root.getLocation()) || !actor.isConnected()
                || passenger != null && (root.getPassengers().size() != 1
                    || !passenger.equals(root.getPassengers().getFirst().getUniqueId()));
        sequence.add(name);
    }

    @EventHandler public void ready(EntityPortalReadyEvent event) {
        if (root == null || !event.getEntity().equals(root)) return;
        event("ready", event.getEntity());
        if (scenario.equals("ready")) event.setCancelled(true);
        if (scenario.equals("empty")) event.setTargetWorld(null);
        if (scenario.equals("ready-change")) event.setTargetWorld(source);
    }

    @EventHandler public void enter(PlayerPortalEvent event) {
        if (root == null || event.getPlayer() != actor) return;
        event("portal", event.getPlayer());
        if (scenario.equals("nether") || scenario.equals("end")) event.setCancelled(true);
        if (scenario.equals("redirect")) event.setTo(changed.clone());
        if (scenario.equals("ready-change")) {
            wrong |= event.getTo().getWorld() != source;
            event.setCancelled(true);
        }
        if (scenario.equals("nether-reuse")) {
            event.setSearchRadius(16);
            event.setCanCreatePortal(false);
        }
        if (scenario.equals("no-create")) {
            event.setSearchRadius(0);
            event.setCanCreatePortal(false);
        }
    }

    @EventHandler public void move(PlayerTeleportEvent event) {
        if (root == null || event.getPlayer() != actor || event instanceof PlayerPortalEvent) return;
        event("move", event.getPlayer());
        if (scenario.equals("teleport")) event.setCancelled(true);
        if (scenario.equals("final")) event.setTo(changed.clone());
        if (scenario.equals("stale")) {
            var local = actor.getLocation().add(4, 0, 0);
            ((CraftPlayer) actor).getHandle().connection.internalTeleport(
                    new net.minecraft.world.entity.PositionMoveRotation(new net.minecraft.world.phys.Vec3(
                            local.getX(), local.getY(), local.getZ()), net.minecraft.world.phys.Vec3.ZERO,
                            local.getYaw(), local.getPitch()), java.util.Set.of());
        }
    }

    @EventHandler public void entity(EntityPortalEvent event) {
        if (root == null || !event.getEntity().equals(root)) return;
        event("entity", event.getEntity());
        if (scenario.equals("cargo")) event.setCancelled(true);
    }

    private void begin() {
        actor.getInventory().clear();
        actor.getInventory().setItem(6, new ItemStack(Material.EMERALD, 17));
        changed = new Location(source, 1599.5, 88, 32.5, 35.0f, 10.0f);
        root = actor;
        if (scenario.equals("cargo")) {
            root = source.spawnEntity(new Location(source, 42.5, 90, 8.5), EntityType.MINECART);
            root.setGravity(false);
            var animal = source.spawn(root.getLocation(), Pig.class);
            animal.setAI(false);
            passenger = animal.getUniqueId();
            check(root.addPassenger(animal), "mount");
        }
        start = root.getLocation();
        var level = ((CraftPlayer) actor).getHandle().level();
        var traveler = ((CraftEntity) root).getHandle();
        BlockPos pos = traveler.blockPosition();
        boolean nether = List.of("ready", "empty", "nether", "no-create", "nether-allow", "nether-reuse", "ready-change").contains(scenario);
        boolean accepted = nether
                ? ((NetherPortalBlock) Blocks.NETHER_PORTAL).portalAsync(level, traveler, pos)
                : ((EndPortalBlock) Blocks.END_PORTAL).portalAsync(level, traveler, pos);
        getLogger().info("GATE_CALLED " + scenario + " accepted=" + accepted);
        actor.getScheduler().runDelayed(this, task -> finish(), null,
                nether && accepted ? 160 : 40);
    }

    private void finish() {
        String order = String.join(",", sequence);
        String expected = switch (scenario) {
            case "ready", "empty" -> "ready";
            case "nether", "no-create", "ready-change" -> "ready,portal";
            case "nether-allow", "nether-reuse" -> "ready,portal,move";
            case "end" -> "portal";
            case "cargo" -> "entity";
            default -> "portal,move";
        };
        boolean retained = true;
        var inv = actor.getInventory();
        for (int i = 0; i < inv.getSize(); i++) {
            var stack = inv.getItem(i);
            retained &= i == 6 ? new ItemStack(Material.EMERALD, 17).equals(stack) : stack == null || stack.isEmpty();
        }
        boolean owned = Bukkit.isOwnedByCurrentRegion(root);
        boolean stayed = owned && root.isValid() && root.getWorld() == source && start.distanceSquared(root.getLocation()) < .01;
        boolean passengers = passenger == null || stayed && root.getPassengers().size() == 1
                && passenger.equals(root.getPassengers().getFirst().getUniqueId());
        boolean destination = switch (scenario) {
            case "redirect", "final" -> actor.getWorld() == source && changed.distanceSquared(actor.getLocation()) < .01;
            case "nether-allow", "nether-reuse" -> actor.getWorld().getEnvironment() == World.Environment.NETHER;
            case "stale" -> actor.getWorld() == source && start.clone().add(4, 0, 0).distanceSquared(actor.getLocation()) < .01;
            case "normal" -> actor.getWorld().getEnvironment() == World.Environment.THE_END;
            default -> stayed;
        };
        boolean pass = !wrong && expected.equals(order) && destination && retained && passengers;
        getLogger().info("GATE_OUTCOME " + scenario + " order=" + (order.isEmpty() ? "none" : order)
                + " origin=" + (!wrong && !sequence.isEmpty()) + " stayed=" + stayed + " destination=" + destination
                + " items=" + retained + " passengers=" + passengers);
        getLogger().info("GATE_DONE " + scenario + " " + (pass ? "PASS" : "FAIL"));
    }
}
