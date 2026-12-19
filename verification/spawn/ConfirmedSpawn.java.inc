    // Independent CocoHeart change, 2026-12-20. Keep one pending request per player.
    private final Set<UUID> pending = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void confirmSpawn(Player player, UUID playerUUID, org.bukkit.Location target, double requestedAt,
                              Boolean completed, Throwable failure) {
        boolean success = failure == null && Boolean.TRUE.equals(completed);
        try {
            if (success) cooldowns.put(playerUUID, requestedAt);
        } finally {
            pending.remove(playerUUID);
        }
        if (failure != null) {
            plugin.getLogger().warning("Spawn teleport failed (" + failure.getClass().getSimpleName() + ")");
        }
        if (!plugin.isEnabled()) return;
        // A teleport can complete in the new region. Do not touch the previous player object after a reconnect.
        player.getScheduler().run(plugin, task -> {
            if (!player.isConnected() || Bukkit.getPlayer(playerUUID) != player || !plugin.isEnabled()) return;
            if (!success) {
                player.sendMessage(Component.text("Teleport was not completed. No cooldown was added.", NamedTextColor.RED));
                return;
            }
            var here = player.getLocation();
            if (target.isWorldLoaded() && target.getWorld() == here.getWorld() && here.distanceSquared(target) <= 4.0) {
                player.sendMessage(Component.text("You went to the world's spawn!", NamedTextColor.GOLD)
                        .clickEvent(ClickEvent.suggestCommand("spawn")));
                plugin.getLogger().info(player.getName() + " went to the world spawn!");
            } else {
                player.sendMessage(Component.text("Teleport completed at another location.", NamedTextColor.GOLD));
            }
            if (settings.isTeleportSound()) {
                player.playSound(here, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1f);
            }
        }, null);
    }
