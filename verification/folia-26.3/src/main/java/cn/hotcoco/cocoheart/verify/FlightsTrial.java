package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.util.Arrays;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** 四人分处四条航线，互不读取其他地区的世界或玩家数据。 */
public final class FlightsTrial extends JavaPlugin implements Listener {
    private static final int START = 4096;
    private static final int STEPS = 160;
    private final Route[] routes = {new Route(0), new Route(1), new Route(2), new Route(3)};
    private final AtomicInteger arrivals = new AtomicInteger();
    private final AtomicInteger done = new AtomicInteger();
    private World world;
    private boolean bend;
    private boolean team;
    private volatile Class<?> currency;
    private volatile Object economy;

    @Override
    public void onEnable() {
        bend = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("corner.trial"));
        world = Bukkit.getWorlds().getFirst();
        require("127.0.0.1".equals(Bukkit.getIp()) && world.getName().equals("cocoheart_trial_flights"));
        team = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("team.trial"));
        if (team) Bukkit.getGlobalRegionScheduler().runDelayed(this, ready -> {
            for (String name : java.util.List.of("ServerHomes", "HaiEconomy", "Vault", "MintAutoBroadcast", "Quick-EnderChest")) {
                require(Bukkit.getPluginManager().isPluginEnabled(name));
            }
            try {
                currency = Class.forName("net.milkbowl.vault.economy.Economy", true,
                        Bukkit.getPluginManager().getPlugin("Vault").getClass().getClassLoader());
                economy = Bukkit.getServicesManager().load(currency);
                require(economy != null);
            } catch (ClassNotFoundException error) {
                throw new IllegalStateException(error);
            }
        }, 2);
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player pilot = event.getPlayer();
        Route route = route(pilot);
        require(route.pilot == null);
        route.pilot = pilot;
        pilot.getScheduler().runDelayed(this, task -> {
            pilot.setInvulnerable(true);
            pilot.getInventory().setChestplate(new ItemStack(Material.ELYTRA));
            var start = new Location(world, START + .5, 310, route.z + .5, -90, 0);
            // 弱网时先站在一块真实的平台上等地形。不能让测试角色悬空等候十几秒。
            world.getChunkAtAsync(START >> 4, route.z >> 4, true).thenRun(() ->
                    Bukkit.getRegionScheduler().run(this, world, START >> 4, route.z >> 4, ready -> {
                        world.getBlockAt(START, 309, route.z).setType(Material.STONE, false);
                        pilot.getScheduler().run(this, origin -> pilot.teleportAsync(start).thenAccept(ok -> {
                            require(ok);
                            if (team) pilot.getScheduler().runDelayed(this, ignored -> route.openStorage(), null, 65);
                            pilot.getScheduler().runDelayed(this, ignored -> {
                                if (arrivals.incrementAndGet() == 4) begin(1);
                            }, null, bend ? 320 : 60);
                        }), null);
                    }));
        }, null, 15);
    }

    private Route route(Player player) {
        String name = player.getName();
        require(name.startsWith("CocoPilot") && name.length() == 10);
        return routes[name.charAt(9) - '0'];
    }

    private void begin(int leg) {
        var ready = new AtomicInteger();
        for (var route : routes) route.prepare(leg, ready);
    }

    @EventHandler
    public void load(ChunkLoadEvent event) {
        if (event.getWorld() != world || !event.isNewChunk()) return;
        for (var r : routes) {
            if (Math.abs(event.getChunk().getZ() - (r.z >> 4)) <= (bend ? 22 : 8)) r.created.incrementAndGet();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void move(PlayerMoveEvent event) {
        if (event instanceof PlayerTeleportEvent || (Math.abs(event.getTo().getX() - event.getFrom().getX()) < .01
                && Math.abs(event.getTo().getZ() - event.getFrom().getZ()) < .01)) return;
        route(event.getPlayer()).sample(event.getTo());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void rejected(io.papermc.paper.event.player.PlayerFailMoveEvent event) {
        var route = route(event.getPlayer());
        getLogger().info("FLIGHTS_MOVE_CHECK site=" + route.index + " leg=" + route.leg
                + " step=" + route.steps + " reason=" + event.getFailReason());
    }

    // 只在专用试验服挂接。按时间记录第四条返程，不修改或延迟任何区块包和回执。
    private static final class Focus extends io.netty.channel.ChannelDuplexHandler {
        private final StringBuilder samples = new StringBuilder();
        private final io.netty.channel.Channel channel;
        private final Object loader;
        private final java.lang.reflect.Field queue;
        private final java.lang.reflect.Method neighbors;
        private final Object feedback;
        private final java.lang.reflect.Field pending;
        private volatile int batches;
        private volatile int acknowledgements;
        private volatile int terrain;
        private volatile long sentAt;
        private volatile int sentIn;
        private final java.util.Queue<?> pendingActions;
        private final java.util.List<String> batchTimes = new java.util.concurrent.CopyOnWriteArrayList<>();

        private final java.util.Queue<String> completed = new java.util.concurrent.ConcurrentLinkedQueue<>();
        private String turn;

        void turning() {
            try {
                turn = System.currentTimeMillis() + "," + batches + "," + acknowledgements + ","
                        + (pending == null ? -1 : pending.getInt(feedback)) + "," + pendingActions.size();
            } catch (IllegalAccessException failure) {
                throw new IllegalStateException(failure);
            }
        }

        Focus(Player pilot) throws ReflectiveOperationException {
            var user = ((org.bukkit.craftbukkit.entity.CraftPlayer) pilot).getHandle();
            channel = user.connection.connection.channel;
            var field = net.minecraft.network.Connection.class.getDeclaredField("pendingActions");
            field.setAccessible(true);
            pendingActions = (java.util.Queue<?>) field.get(user.connection.connection);
            loader = user.getClass().getMethod("moonrise$getChunkLoader").invoke(user);
            queue = loader.getClass().getDeclaredField("sendQueue");
            neighbors = loader.getClass().getDeclaredMethod("areNeighboursGenerated", int.class, int.class, int.class);
            queue.setAccessible(true);
            neighbors.setAccessible(true);
            var sender = user.connection.chunkSender;
            Object active;
            try {
                active = sender.getClass().getField("cocoheart$feedback").get(sender);
            } catch (NoSuchFieldException official) {
                active = null;
            }
            feedback = active;
            pending = active == null ? null : active.getClass().getDeclaredField("pending");
            if (pending != null) pending.setAccessible(true);
            channel.pipeline().addBefore("packet_handler", "cocoheart-flight-check", this);
        }

        @Override
        public void write(io.netty.channel.ChannelHandlerContext ctx, Object message, io.netty.channel.ChannelPromise promise)
                throws Exception {
            if (message instanceof net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket packet) {
                ++terrain;
                if (packet.x() == 266 && packet.z() == 752) {
                    sentAt = System.currentTimeMillis();
                    sentIn = batches + 1;
                    // 只跟踪地标，不刷新通道、不等待结果。完成回调不代表客户端已读取。
                    long started = sentAt;
                    int batch = sentIn;
                    promise = promise.unvoid();
                    promise.addListener(done -> completed.add(started + "," + System.currentTimeMillis()
                            + "," + batch + "," + (done.isSuccess() ? 1 : 0)));
                }
            }
            if (message instanceof net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket) {
                ++batches;
                batchTimes.add(batches + "," + System.currentTimeMillis() + "," + terrain);
            }
            super.write(ctx, message, promise);
        }

        @Override
        public void channelRead(io.netty.channel.ChannelHandlerContext ctx, Object message) throws Exception {
            if (message instanceof net.minecraft.network.protocol.game.ServerboundChunkBatchReceivedPacket) ++acknowledgements;
            super.channelRead(ctx, message);
        }

        void sample(int step, Player player) {
            if (step < 40 || step > 100) return;
            try {
                var waiting = (it.unimi.dsi.fastutil.longs.LongPriorityQueue) queue.get(loader);
                samples.append(step).append(',').append(System.currentTimeMillis())
                        .append(',').append(player.getWorld().isChunkLoaded(266, 752) ? 1 : 0)
                        .append(',').append((boolean) neighbors.invoke(loader, 266, 752, 1) ? 1 : 0)
                        .append(',').append(player.isChunkSent(Chunk.getChunkKey(266, 752)) ? 1 : 0)
                        .append(',').append(channel.isWritable() ? 1 : 0)
                        .append(',').append(waiting.size())
                        .append(',').append(pending == null ? -1 : pending.getInt(feedback))
                        .append(',').append(batches).append(',').append(acknowledgements)
                        .append(',').append(terrain).append(',').append(sentAt)
                        .append(',').append(pendingActions.size()).append(',').append(sentIn).append(';');
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException(ex);
            }
        }

        void detach() {
            if (channel.pipeline().context(this) != null) channel.pipeline().remove(this);
        }
    }

    private final class Route {
        Focus focus;
        final int index;
        final int z;
        final AtomicInteger created = new AtomicInteger();
        final long[] times = new long[STEPS];
        volatile Player pilot;
        int leg;
        int steps;
        int missing;
        int ahead;
        int generated;
        long owner;
        long previous;
        long longest;
        int ticks;

        Route(int index) {
            this.index = index;
            boolean swap = java.nio.file.Files.isRegularFile(java.nio.file.Path.of("swap-routes.trial"));
            z = 8192 + 1280 * (swap ? 3 - index : index);
        }

        void openStorage() {
            require(Bukkit.isOwnedByCurrentRegion(pilot) && pilot.performCommand("sethome route"));
            require(pilot.performCommand("ec"));
            pilot.getScheduler().runDelayed(FlightsTrial.this, ignored -> {
                var top = pilot.getOpenInventory().getTopInventory();
                require(top.getType() == org.bukkit.event.inventory.InventoryType.ENDER_CHEST && top.isEmpty());
                top.setItem(0, new ItemStack(Material.EMERALD, index + 1));
                pilot.closeInventory();
                require(balance() == 100.0);
                getLogger().info("PILOT_READY " + index);
            }, null, 15);
        }

        double balance() {
            try {
                require(Bukkit.getServicesManager().load(currency) == economy);
                return (double) currency.getMethod("getBalance", org.bukkit.OfflinePlayer.class).invoke(economy, pilot);
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException(error);
            }
        }

        void checkTeam() {
            require(Bukkit.isOwnedByCurrentRegion(pilot));
            require(new ItemStack(Material.EMERALD, index + 1).equals(pilot.getEnderChest().getItem(0)));
            double money = balance();
            require(money == (index % 2 == 0 ? 87.5 : 112.5));
            getLogger().info("PILOT_BUSINESS id=" + index + " amount=" + money + " emeralds=" + (index + 1));
        }

        void prepare(int number, AtomicInteger ready) {
            pilot.getScheduler().runDelayed(FlightsTrial.this, ignored -> {
                owner = TickRegionScheduler.getCurrentRegion().id;
                generated = created.get();
                leg = number;
                if (number == 1 && z == 12032 && java.nio.file.Files.isRegularFile(java.nio.file.Path.of("trace.trial"))) {
                    try { focus = new Focus(pilot); }
                    catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
                }
                if (number == 2 && focus != null) focus.turning();
                steps = missing = ahead = ticks = 0;
                previous = longest = 0;
                if (number == 1) {
                    world.getBlockAt(START, 309, z).setType(Material.AIR, false);
                    ((org.bukkit.craftbukkit.entity.CraftPlayer) pilot).getHandle().setOnGround(false);
                }
                pilot.setGliding(true);
                if (ready.incrementAndGet() == routes.length) {
                    var ids = new HashSet<Long>();
                    for (var route : routes) require(ids.add(route.owner));
                    getLogger().info("FLIGHTS_START " + number);
                }
                pilot.getScheduler().runAtFixedRate(FlightsTrial.this, task -> {
                    long now = System.nanoTime();
                    if (previous != 0) longest = Math.max(longest, now - previous);
                    previous = now;
                    require(++ticks <= 600 && pilot.isOnline() && pilot.getWorld() == world);
                    if (team && number == 1 && ticks == 45 && index % 2 == 0) {
                        require(pilot.performCommand("pay CocoPilot" + (index + 1) + " 12.50"));
                    }
                    if (steps != STEPS) return;
                    if (team && number == 2) checkTeam();
                    task.cancel();
                    report();
                    if (done.incrementAndGet() == routes.length * number) {
                        if (number == 1) begin(2);
                        else getLogger().info("FIELD_DONE flights");
                    }
                }, null, 1, 1);
            }, null, number == 1 ? 1 : 40);
        }

        void sample(Location to) {
            if (leg == 0 || steps == STEPS) return;
            int direction = leg == 1 ? 1 : -1;
            int distance = leg == 1 ? steps + 1 : STEPS - steps - 1;
            int turn = bend ? Math.max(0, distance - 80) : 0;
            boolean alongZ = bend && (leg == 1 ? distance > 80 : distance >= 80);
            double expected = START + .5 + (distance - turn) * 2;
            if (Math.abs(to.getX() - expected) >= .01 || Math.abs(to.getZ() - z - .5 - 2 * turn) >= .01
                    || !pilot.isGliding() || owner != TickRegionScheduler.getCurrentRegion().id) {
                throw new IllegalStateException("flight step=" + steps + " x=" + to.getX() + " expected=" + expected
                        + " z=" + to.getZ() + " gliding=" + pilot.isGliding() + " region=" + owner
                        + " current=" + TickRegionScheduler.getCurrentRegion().id);
            }
            times[steps++] = System.nanoTime();
            if (leg == 2 && focus != null) focus.sample(steps, pilot);
            int x = to.getBlockX() >> 4;
            int row = to.getBlockZ() >> 4;
            if (!pilot.isChunkSent(Chunk.getChunkKey(x, row))) missing++;
            if (!pilot.isChunkSent(Chunk.getChunkKey(x + (alongZ ? 0 : direction), row + (alongZ ? direction : 0)))) ahead++;
        }

        void report() {
            if (focus != null && leg == 2) {
                focus.detach();
                getLogger().info("FLIGHT_TURN " + focus.turn);
                for (String entry : focus.completed) getLogger().info("FLIGHT_WRITE " + entry);
                getLogger().info("FLIGHT_BATCHES " + String.join(";", focus.batchTimes));
                getLogger().info("FLIGHT_TRACE " + focus.samples);
            }
            long[] gaps = new long[STEPS - 1];
            for (int i = 1; i < STEPS; i++) gaps[i - 1] = times[i] - times[i - 1];
            Arrays.sort(gaps);
            int distance = leg == 1 ? 320 : 0;
            int turn = bend ? distance / 2 : 0;
            require(Math.abs(pilot.getLocation().getX() - START - .5 - (distance - turn)) < .01
                    && Math.abs(pilot.getLocation().getZ() - z - .5 - turn) < .01);
            getLogger().info("FLIGHTS_LEG id=" + index + " leg=" + leg + " region=" + owner
                    + " created=" + (created.get() - generated) + " missing=" + missing + " ahead=" + ahead
                    + " first=" + times[0] + " last=" + times[STEPS - 1] + " gap95=" + gaps[151] + " tickMax=" + longest);
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalStateException("incomplete multi-user flight");
    }
}
