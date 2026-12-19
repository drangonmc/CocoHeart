package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.ItemStackWithSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.TagValueInput;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 旧版只在新世界中运行。使用原生玩家对象和正式读写方法，不登录或冒用任何线上身份。 */
public final class LegacyPlayerProbe extends JavaPlugin {
    private static final String WORLD = "cocoheart_trial_legacy_player";
    private final String phase = System.getProperty("playerCheck.phase", "");

    private static void require(boolean ok, String point) {
        if (!ok) throw new IllegalStateException("legacy player check " + point);
    }

    @Override public void onEnable() {
        var world = Bukkit.getWorld(WORLD);
        require(world != null && Bukkit.getIp().equals("127.0.0.1") && Bukkit.hasWhitelist()
                && Bukkit.getOnlinePlayers().isEmpty() && List.of("create", "read").contains(phase), "isolated world");
        Bukkit.getRegionScheduler().execute(this, world, 0, 0, () -> {
            var level = ((CraftWorld) world).getHandle();
            var id = Identifier.parse("hotcocodaily:calendar");
            require(BuiltInRegistries.ITEM.containsKey(id), "calendar missing");
            Item calendar = BuiltInRegistries.ITEM.getValue(id);
            require(calendar != null && calendar != Items.AIR, "calendar definition");
            checkPlayer(level, "CocoSatchel", calendar, 7, Items.GOLD_INGOT, 19);
            checkPlayer(level, "CocoLocker", Items.DIAMOND, 11, calendar, 13);
            checkPlayer(level, "CocoPlain", Items.DIAMOND, 17, Items.GOLD_INGOT, 23);
            getLogger().info("OLD_PLAYERS_DONE " + phase);
        });
    }

    private void checkPlayer(ServerLevel level, String label, Item pack, int size, Item box, int amount) {
        NameAndId identity = NameAndId.createOffline(label);
        var storage = level.getServer().getPlayerList().playerIo;
        var file = storage.getPlayerDir().toPath().resolve(identity.id() + ".dat");
        if (phase.equals("create")) {
            require(Files.notExists(file), "unexpected existing player");
            var source = actor(level, identity);
            source.getInventory().setItem(7, new ItemStack(pack, size));
            source.getEnderChestInventory().setItem(17, new ItemStack(box, amount));
            storage.save(source);
        }
        require(Files.isRegularFile(file), "missing player file");
        var raw = storage.load(identity).orElseThrow();
        var problems = new ProblemReporter.Collector();
        var input = TagValueInput.create(problems, level.registryAccess(), raw);
        var restored = actor(level, identity);
        restored.getInventory().load(input.listOrEmpty("Inventory", ItemStackWithSlot.CODEC));
        restored.getEnderChestInventory().fromSlots(input.listOrEmpty("EnderItems", ItemStackWithSlot.CODEC));
        require(problems.isEmpty(), "reporter");
        verify(restored.getInventory(), 7, pack, size);
        verify(restored.getEnderChestInventory(), 17, box, amount);
        getLogger().info("OLD_PLAYER " + label + " pack=" + size + " box=" + amount);
    }

    private static ServerPlayer actor(ServerLevel level, NameAndId identity) {
        var actor = new ServerPlayer(level.getServer(), level, identity.toUncompletedGameProfile(), ClientInformation.createDefault());
        actor.setPos(7.5, -60, 7.5);
        require(actor.connection == null && actor.getUUID().equals(identity.id()), "actor identity");
        return actor;
    }

    private static void verify(net.minecraft.world.Container storage, int expected, Item type, int amount) {
        for (int i = 0; i < storage.getContainerSize(); i++) {
            ItemStack stack = storage.getItem(i);
            require(i == expected ? stack.is(type) && stack.getCount() == amount : stack.isEmpty(), "slot " + i);
        }
    }
}
