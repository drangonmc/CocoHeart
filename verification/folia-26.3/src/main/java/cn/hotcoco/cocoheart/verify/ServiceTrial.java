package cn.hotcoco.cocoheart.verify;

import io.papermc.paper.threadedregions.TickRegionScheduler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** 每个世界只装一个真实业务插件及其所需服务。用实际命令和客户端背包操作验收。 */
public final class ServiceTrial extends JavaPlugin implements Listener {
    private final boolean together = Files.exists(Path.of("together.trial"));
    private final boolean closeFirst = Files.exists(Path.of("close-first.trial"));
    private final boolean stop = Files.exists(Path.of("stop.trial"));
    private final AtomicInteger waiting = new AtomicInteger();
    private final boolean read = Files.exists(Path.of("read.trial"));
    private final String kind = System.getProperty("trial.service");
    private final Set<Long> regions = ConcurrentHashMap.newKeySet();
    private final Set<Player> actors = ConcurrentHashMap.newKeySet();
    private final AtomicInteger ready = new AtomicInteger();
    private final AtomicInteger complete = new AtomicInteger();
    private volatile Plugin sample;
    private volatile Class<?> currency;
    private volatile Object provider;

    @Override
    public void onEnable() {
        require(Bukkit.getIp().equals("127.0.0.1") && Bukkit.getWorlds().getFirst().getName()
                .equals("cocoheart_trial_service"), "isolation");
        require(Set.of("pVaults", "ServerHomes", "SimpleHomes", "HaiEconomy", "AxoVaults", "Quick-EnderChest", "enderlink", "EnhancedEchest").contains(kind), "sample");
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getGlobalRegionScheduler().runDelayed(this, tick -> {
            sample = Bukkit.getPluginManager().getPlugin(kind);
            require(sample != null && sample.isEnabled() && sample.getPluginMeta().isFoliaSupported(), "inactive");
            if (together) {
                require(vault() && enabled("MintAutoBroadcast") && enabled("ServerHomes"), "missing plugins");
            }
            if (together || kind.equals("HaiEconomy")) {
                Plugin economy = Bukkit.getPluginManager().getPlugin("HaiEconomy");
                require(economy != null && economy.isEnabled(), "economy");
                Plugin vault = Bukkit.getPluginManager().getPlugin("Vault");
                require(vault != null && vault.isEnabled(), "missing Vault");
                try {
                    currency = Class.forName("net.milkbowl.vault.economy.Economy", true, vault.getClass().getClassLoader());
                    provider = Bukkit.getServicesManager().load(currency);
                    require(provider != null && provider.getClass().getClassLoader() == economy.getClass().getClassLoader(), "provider");
                } catch (ReflectiveOperationException error) {
                    throw new IllegalStateException(error);
                }
            }
            getLogger().info("SERVICE_READY " + kind);
        }, 15);
    }

    @EventHandler
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        require(Set.of("CocoWest", "CocoEast").contains(p.getName()), "player");
        p.setInvulnerable(true);
        later(p, 10, () -> {
            if (read) {
                if (vault()) {
                    require(p.getInventory().all(material(p)).isEmpty(), "duplicate in bag");
                    if (together) {
                        require(p.getLocation().getBlockX() == away(p), "not away");
                        checkPayment(p);
                        require(p.performCommand("home base"), "home command");
                        awaitHome(p, 240);
                    } else open(p);
                } else {
                    verifyBag(p);
                    if (kind.equals("HaiEconomy")) balances(p);
                    else {
                        require(p.getLocation().getBlockX() == away(p), "not away");
                        require(p.performCommand("home base"), "home command");
                        awaitHome(p, 240);
                    }
                }
            } else {
                move(p, home(p), () -> {
                    require(regions.add(TickRegionScheduler.getCurrentRegion().id), "regions merged");
                    require(p.getInventory().isEmpty(), "nonempty fixture");
                    p.getInventory().setItem(7, new ItemStack(material(p), amount(p)));
                    p.saveData();
                    actors.add(p);
                    if (ready.incrementAndGet() == 2) {
                        for (Player actor : actors) later(actor, 5, () -> begin(actor));
                    }
                });
            }
        });
    }

    private void begin(Player p) {
        if (together || kind.equals("HaiEconomy")) {
            if (together) require(p.performCommand("sethome base"), "sethome");
            expectCommand("pay");
            if (west(p)) {
                require(balance(p) == 100.0, "initial balance");
                require(p.performCommand("pay CocoEast 12.50"), "pay command");
            }
            later(p, 40, () -> {
                if (together) {
                    checkPayment(p);
                    open(p);
                } else balances(p);
            });
        } else if (vault()) {
            open(p);
        } else {
            if (kind.equals("SimpleHomes")) expectCommand("sethome");
            require(p.performCommand("sethome base"), "sethome command");
            later(p, 40, () -> move(p, away(p), () -> {
                p.saveData();
                finish(p, "away=" + away(p));
            }));
        }
    }

    private void expectCommand(String command) {
        var cmd = Bukkit.getPluginCommand(command);
        Plugin expected = command.equals("pay") ? Bukkit.getPluginManager().getPlugin("HaiEconomy") : sample;
        require(cmd != null && cmd.getPlugin() == expected, "unexpected command owner");
    }

    private double balance(Player p) {
        try {
            return (double) currency.getMethod("getBalance", OfflinePlayer.class).invoke(provider, p);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    private boolean enabled(String name) {
        return Bukkit.getPluginManager().isPluginEnabled(name);
    }

    private void checkPayment(Player p) {
        require(enabled("HaiEconomy") && enabled("Vault") && Bukkit.getServicesManager().load(currency) == provider,
                "payment service changed");
        require(enabled("ServerHomes") && enabled("MintAutoBroadcast"), "unrelated plugins stopped");
        double amount = balance(p);
        require(amount == (west(p) ? 87.5 : 112.5), "wrong balance");
        getLogger().info("TEAM_MONEY " + p.getName() + " " + amount);
    }

    private void balances(Player p) {
        double value = balance(p);
        getLogger().info("SERVICE_BALANCE " + p.getName() + " " + value);
        require(value == (west(p) ? 87.5 : 112.5), "wrong account");
        if (stop && !read) stopBeforeClose();
        else finish(p, "paid=" + value);
    }

    private void awaitHome(Player p, int left) {
        later(p, 4, () -> {
            require(left > 0, "home timed out");
            if (p.getLocation().getBlockX() != home(p)) awaitHome(p, left - 4);
            else {
                require(p.getWorld() == Bukkit.getWorlds().getFirst() && p.getLocation().getBlockZ() == 8, "home");
                if (together) {
                    getLogger().info("TEAM_HOME " + p.getName() + " " + home(p));
                    open(p);
                } else finish(p, "home=" + home(p));
            }
        });
    }

    private void open(Player p) {
        if (kind.equals("pVaults")) expectCommand("vault");
        String cmd = switch (kind) {
            case "Quick-EnderChest" -> "ec";
            case "enderlink" -> "enderlink";
            case "EnhancedEchest" -> "enderchest";
            default -> "vault 1";
        };
        if (kind.equals("EnhancedEchest")) p.addAttachment(this, "enhancedechest.command.open", true);
        require(p.performCommand(cmd), "vault command");
        awaitWindow(p, 20, 10);
    }

    private void awaitWindow(Player p, int ticks, int attempts) {
        later(p, ticks, () -> {
            Inventory top = p.getOpenInventory().getTopInventory();
            if (top.getSize() < 9 && attempts > 0) {
                awaitWindow(p, 5, attempts - 1);
                return;
            }
            require(top.getSize() >= 9, "vault not open");
            if (read) {
                verifyVault(p, top);
                return;
            }
            verifyBag(p);
            var handle = ((CraftPlayer) p).getHandle();
            var menu = handle.containerMenu;
            int index = -1;
            for (var slot : menu.slots) {
                if (slot.container == handle.getInventory() && slot.getContainerSlot() == 7) index = slot.index;
            }
            require(index >= 0, "missing hotbar");
            getLogger().info("SERVICE_CLICK " + p.getName() + " " + menu.containerId + " " + menu.getStateId() + " " + index);
            later(p, 35, () -> verifyVault(p, top));
        });
    }

    private void verifyVault(Player p, Inventory top) {
        require(p.getOpenInventory().getTopInventory().equals(top) && p.getItemOnCursor().getType().isAir(), "closed menu");
        var stored = top.all(material(p));
        getLogger().info("SERVICE_COUNT " + p.getName() + " stacks=" + stored.size()
                + " player=" + p.getInventory().all(material(p)).size());
        var other = west(p) ? Material.DIAMOND : Material.EMERALD;
        require(stored.size() == 1 && stored.values().iterator().next().getAmount() == amount(p)
                && top.all(other).isEmpty() && p.getInventory().all(material(p)).isEmpty()
                && p.getInventory().all(other).isEmpty(), "vault contents");
        int slot = stored.keySet().iterator().next();
        if (stop && !read) {
            require(slot == 0, "unexpected target slot");
            if (closeFirst) {
                p.closeInventory();
                later(p, 20, () -> {
                    require(!p.getOpenInventory().getTopInventory().equals(top), "still open");
                    getLogger().info("SERVICE_CLOSED " + p.getName());
                    stopBeforeClose();
                });
            } else {
                if (west(p) && Files.exists(Path.of("busy.trial"))) p.setItemOnCursor(new ItemStack(Material.FEATHER));
                if (west(p) && Files.exists(Path.of("recent.trial"))) {
                    p.closeInventory();
                    getLogger().info("SERVICE_RECENT " + p.getName());
                } else getLogger().info("SERVICE_OPEN " + p.getName());
                stopBeforeClose();
            }
            return;
        }
        p.closeInventory();
        later(p, 15, () -> {
            require(p.getInventory().all(material(p)).isEmpty(), "item returned after close");
            p.saveData();
            finish(p, "vaultSlot=" + slot);
        });
    }

    @EventHandler
    public void tryReopen(org.bukkit.event.inventory.InventoryCloseEvent event) {
        if (read || !Files.exists(Path.of("reopen.trial")) || !(event.getPlayer() instanceof Player p)
                || event.getInventory().getSize() != 54 || !west(p) || !sample.isEnabled()) return;
        if (!attempted.compareAndSet(false, true)) return;
        later(p, 4, () -> {
            require(sample.isEnabled(), "already disabled");
            require(p.performCommand("vault 1"), "reopen command");
        });
    }

    private final java.util.concurrent.atomic.AtomicBoolean attempted = new java.util.concurrent.atomic.AtomicBoolean();

    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
    public void opened(org.bukkit.event.inventory.InventoryOpenEvent event) {
        if (attempted.get() && event.isCancelled() && event.getInventory().getSize() == 54) {
            getLogger().info("SERVICE_REOPEN_BLOCKED");
        }
    }

    private void maintenance(boolean busy) {
        getLogger().info("SERVICE_MAINTAIN " + (busy ? "busy" : "ready"));
        if (busy) {
            var count = new AtomicInteger();
            for (Player p : actors) later(p, 40, () -> {
                require(sample.isEnabled() && p.getOpenInventory().getTopInventory().getSize() == 54, "unexpected close");
                if (west(p)) {
                    require(p.getItemOnCursor().getType() == Material.FEATHER, "cursor");
                    p.setItemOnCursor(null);
                }
                if (count.incrementAndGet() == 2) maintenance(false);
            });
            return;
        }
        var deadline = new AtomicInteger(320);
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, handle -> {
            require(deadline.decrementAndGet() > 0, "maintenance timeout");
            if (sample.isEnabled()) return;
            handle.cancel();
            getLogger().info("SERVICE_STOPPED " + kind);
            for (Player p : actors) later(p, 5, () -> {
                require(p.getOpenInventory().getTopInventory().getSize() == 5, "vault still open");
                require(p.getInventory().all(material(p)).isEmpty(), "duplicate after maintenance");
                p.saveData();
                finish(p, "vaultSlot=0");
            });
        }, 1, 1);
    }

    private void stopBeforeClose() {
        if (waiting.incrementAndGet() != 2) return;
        if (Files.exists(Path.of("maintain.trial"))) {
            maintenance(Files.exists(Path.of("busy.trial")));
            return;
        }
        Bukkit.getGlobalRegionScheduler().execute(this, () -> {
            Bukkit.getPluginManager().disablePlugin(sample);
            require(!sample.isEnabled(), "did not stop");
            if (kind.equals("HaiEconomy")) {
                require(Bukkit.getServicesManager().load(currency) != provider, "old payment provider");
            }
            getLogger().info("SERVICE_STOPPED " + kind);
            for (Player p : actors) later(p, 10, () -> {
                if (vault()) {
                    getLogger().info("SERVICE_MENU " + p.getName() + " size=" + p.getOpenInventory().getTopInventory().getSize());
                    p.closeInventory();
                    require(p.getInventory().all(material(p)).isEmpty(), "duplicate after plugin stop");
                }
                p.saveData();
                finish(p, vault() ? "vaultSlot=0" : "providerRemoved=true");
            });
        });
    }

    private void verifyBag(Player p) {
        require(new ItemStack(material(p), amount(p)).equals(p.getInventory().getItem(7))
                && p.getInventory().all(material(p)).size() == 1
                && p.getInventory().all(west(p) ? Material.DIAMOND : Material.EMERALD).isEmpty(), "bag");
    }

    private void finish(Player p, String result) {
        if (!vault()) verifyBag(p);
        if (together && !read) {
            require(!sample.isEnabled(), "target not disabled");
            p.sendMessage("TEAM-AFTER");
            move(p, away(p), () -> later(p, 41, () -> {
                checkPayment(p);
                p.saveData();
                record(p, result);
            }));
        } else record(p, result);
    }

    private void record(Player p, String result) {
        getLogger().info("SERVICE_ACTOR " + p.getName() + " " + result + " items=" + amount(p));
        if (complete.incrementAndGet() == 2) {
            require(read || regions.size() == 2, "region count");
            getLogger().info("SERVICE_DONE " + kind + " read=" + read);
        }
    }

    private void move(Player p, int x, Runnable next) {
        p.teleportAsync(new Location(p.getWorld(), x + .5, -60, 8.5)).thenAccept(ok -> {
            require(ok, "fixture teleport");
            later(p, 6, () -> {
                require(p.getLocation().getBlockX() == x, "fixture arrival");
                next.run();
            });
        });
    }

    private void later(Player p, int ticks, Runnable job) {
        p.getScheduler().runDelayed(this, step -> {
            require(Bukkit.isOwnedByCurrentRegion(p), "ownership");
            job.run();
        }, null, ticks);
    }

    private boolean vault() { return Set.of("pVaults", "AxoVaults", "Quick-EnderChest", "enderlink", "EnhancedEchest").contains(kind); }
    private static boolean west(Player p) { return p.getName().equals("CocoWest"); }
    private static int home(Player p) { return west(p) ? -1536 : 1536; }
    private static int away(Player p) { return west(p) ? -512 : 512; }
    private static int amount(Player p) { return west(p) ? 9 : 7; }
    private static Material material(Player p) { return west(p) ? Material.EMERALD : Material.DIAMOND; }
    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException("service " + message);
    }
}
