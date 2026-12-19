package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.util.List;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.ItemStackWithSlot;
import net.minecraft.world.entity.EntityEquipment;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.storage.TagValueInput;
import org.bukkit.Bukkit;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;

/** 旧版只在新世界中运行。使用原生玩家对象和正式读写方法，不登录或冒用任何线上身份。 */
public final class LegacyPlayerProbe extends JavaPlugin {
    private static final String WORLD = "cocoheart_trial_legacy_player";
    private final boolean pockets = Boolean.getBoolean("playerCheck.pockets");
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
            var ordinary = new ItemStack(Items.DIAMOND, 17);
            if (pockets) {
                var stored = new ItemStack(Items.GOLD_INGOT, 23);
                checkPlayer(level, "CocoPouch", pouch(calendar), stored, ItemStack.EMPTY);
                checkPlayer(level, "CocoShell", shell(new ItemStack(calendar)), stored, ItemStack.EMPTY);
                checkPlayer(level, "CocoLeft", ordinary, stored, new ItemStack(calendar));
                checkPlayer(level, "CocoDeep", ordinary, shell(pouch(calendar)), ItemStack.EMPTY);
                // 只有这个样本将相同文本当普通自定义资料保存，不能误认成真实日历。
                var note = new CompoundTag();
                note.putString("id", "hotcocodaily:calendar");
                note.putInt("count", 1);
                ordinary.set(DataComponents.CUSTOM_DATA, CustomData.of(note));
            } else {
                checkPlayer(level, "CocoSatchel", new ItemStack(calendar, 7), new ItemStack(Items.GOLD_INGOT, 19), ItemStack.EMPTY);
                checkPlayer(level, "CocoLocker", new ItemStack(Items.DIAMOND, 11), new ItemStack(calendar, 13), ItemStack.EMPTY);
            }
            checkPlayer(level, "CocoPlain", ordinary, new ItemStack(Items.GOLD_INGOT, 23), ItemStack.EMPTY);
            getLogger().info("OLD_PLAYERS_DONE " + phase);
        });
    }

    private static ItemStack pouch(Item calendar) {
        var stack = new ItemStack(Items.BUNDLE);
        stack.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(new ItemStackTemplate(calendar, 1))));
        return stack;
    }

    private static ItemStack shell(ItemStack item) {
        var stack = new ItemStack(Items.SHULKER_BOX);
        stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(
                List.of(ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY, item)));
        return stack;
    }

    private void checkPlayer(ServerLevel level, String label, ItemStack pack, ItemStack box, ItemStack offhand) {
        NameAndId identity = NameAndId.createOffline(label);
        var storage = level.getServer().getPlayerList().playerIo;
        var file = storage.getPlayerDir().toPath().resolve(identity.id() + ".dat");
        if (phase.equals("create")) {
            require(Files.notExists(file), "unexpected existing player");
            var source = actor(level, identity);
            source.getInventory().setItem(7, pack.copy());
            source.getEnderChestInventory().setItem(17, box.copy());
            if (!offhand.isEmpty()) source.setItemSlot(EquipmentSlot.OFFHAND, offhand.copy());
            storage.save(source);
        }
        require(Files.isRegularFile(file), "missing player file");
        var raw = storage.load(identity).orElseThrow();
        var problems = new ProblemReporter.Collector();
        var input = TagValueInput.create(problems, level.registryAccess(), raw);
        var restored = actor(level, identity);
        restored.getInventory().load(input.listOrEmpty("Inventory", ItemStackWithSlot.CODEC));
        restored.getEnderChestInventory().fromSlots(input.listOrEmpty("EnderItems", ItemStackWithSlot.CODEC));
        var equipment = input.read("equipment", EntityEquipment.CODEC).orElseGet(EntityEquipment::new);
        require(ItemStack.matches(equipment.get(EquipmentSlot.OFFHAND), offhand), "offhand " + label);
        require(problems.isEmpty(), "reporter");
        verify(restored.getInventory(), 7, pack);
        verify(restored.getEnderChestInventory(), 17, box);
        getLogger().info("OLD_PLAYER " + label + " pack=" + pack.getCount() + " box=" + box.getCount()
                + " offhand=" + offhand.getCount());
    }

    private static ServerPlayer actor(ServerLevel level, NameAndId identity) {
        var actor = new ServerPlayer(level.getServer(), level, identity.toUncompletedGameProfile(), ClientInformation.createDefault());
        actor.setPos(7.5, -60, 7.5);
        require(actor.connection == null && actor.getUUID().equals(identity.id()), "actor identity");
        return actor;
    }

    private static void verify(net.minecraft.world.Container storage, int expected, ItemStack wanted) {
        for (int i = 0; i < storage.getContainerSize(); i++) {
            ItemStack stack = storage.getItem(i);
            require(i == expected ? ItemStack.matches(stack, wanted) : stack.isEmpty(), "slot " + i);
        }
    }
}
