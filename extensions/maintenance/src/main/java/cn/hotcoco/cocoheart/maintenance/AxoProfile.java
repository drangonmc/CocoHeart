package cn.hotcoco.cocoheart.maintenance;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/** 只读。仅支持核对过的 AxoVaults 2.0.4 本地 YAML 个人仓库。 */
final class AxoProfile {
    private static final String HASH = "187c61372625a7f558f23e3ae3b8beb32aa133d8fd8cb9cd6fe1e2f1613bcddd";
    private static final String HOLDER = "org.axostudio.axovaults.gui.AxoInventoryHolder";
    private final ClassLoader loader;
    private final Path folder;
    private final Path archive;

    AxoProfile(Plugin plugin) throws Exception {
        loader = plugin.getClass().getClassLoader();
        folder = plugin.getDataFolder().toPath().toAbsolutePath().normalize();
        archive = Path.of(plugin.getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    void checkSource() throws Exception {
        if (!Files.isRegularFile(archive) || Files.size(archive) != 556212
                || !HASH.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(archive))))) {
            throw new IOException("插件文件与已核对的 AxoVaults 2.0.4 不同");
        }
        checkConfig();
    }

    // 只在全局地区核对已经校验过文件的 2.0.4。它没有公开当前仓库目录的接口。
    // 仅凭磁盘配置会把尚未生效的修改当成现状。结构不符时拒绝维护。
    boolean usesLocalVaults(Plugin plugin) {
        try {
            Object storage = field(plugin, "storage");
            if (storage == null || storage.getClass().getClassLoader() != loader) return false;
            Object backend = call(storage, "backend");
            return backend != null && backend.getClass().getClassLoader() == loader
                    && backend.getClass().getName().equals("org.axostudio.axovaults.storage.backend.YamlStorageBackend")
                    && field(backend, "vaultRoot") instanceof java.io.File root
                    && folder.resolve("vaults").equals(root.toPath().toAbsolutePath().normalize());
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return false;
        }
    }

    private static Object field(Object receiver, String name) throws ReflectiveOperationException {
        var field = receiver.getClass().getDeclaredField(name);
        if (!field.trySetAccessible()) throw new IllegalAccessException(name);
        return field.get(receiver);
    }

    void checkConfig() throws Exception {
        var config = load(folder.resolve("config.yml"));
        if (!"YAML".equals(config.getString("storage.type"))
                || !config.getBoolean("storage.backends.YAML.enabled")
                || !"vaults".equals(config.getString("storage.backends.YAML.vault-directory"))) {
            throw new IOException("仅支持已配置 YAML 且使用默认 vaults 目录的试验服");
        }
    }

    boolean owns(Inventory top) {
        var holder = top.getHolder(false);
        return holder != null && holder.getClass().getClassLoader() == loader;
    }

    record Key(UUID player, int number) {}
    record Page(UUID player, int number, int size, String items, long revision, Object vault) {
        Key key() { return new Key(player, number); }
    }

    boolean isVault(Inventory top) throws Exception {
        var holder = top.getHolder(false);
        return holder != null && holder.getClass().getName().equals(HOLDER) && "VAULT".equals(call(holder, "type").toString());
    }

    Page snapshot(Player player, Inventory top) throws Exception {
        Object holder = top.getHolder(false);
        if (holder == null || !holder.getClass().getName().equals(HOLDER)
                || !"VAULT".equals(call(holder, "type").toString())) {
            throw new IOException("请先退出仓库列表和管理界面");
        }
        Object data = call(holder, "vault");
        int size = (int) call(data, "size");
        int number = (int) call(data, "number");
        int start = (int) call(holder, "storageStart");
        int count = (int) call(holder, "storageSlots");
        ItemStack[] contents = ((ItemStack[]) call(data, "contents")).clone();
        if (!player.getUniqueId().equals(call(data, "owner")) || (boolean) call(holder, "readOnly")
                || number < 1 || size != 54 || contents.length != size || top.getSize() != 54
                || start != 0 || count != 45 || (boolean) call(holder, "transitioning")) {
            throw new IOException("只支持本人默认 54 格仓库的第一页，已停止核对。起点 " + start
                    + "，可见格 " + count + "，容量 " + contents.length);
        }
        // 底部九格是翻页按钮，不能当成货物。未展示的九格保留原来的内容。
        for (int slot = 0; slot < count; slot++) {
            if (!(boolean) holder.getClass().getMethod("isStorageSlot", int.class).invoke(holder, slot)) {
                throw new IOException("储物格位置变化");
            }
            contents[slot] = top.getItem(slot);
        }
        String hash = contentHash(ItemStack.serializeItemsAsBytes(contents));
        return new Page(player.getUniqueId(), number, size, hash, (long) call(data, "revision"), data);
    }

    private static String contentHash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    boolean matches(Page page) throws Exception {
        Path store = folder.resolve("vaults");
        Path owner = store.resolve(page.player().toString());
        if (Files.isSymbolicLink(store) || Files.isSymbolicLink(owner)) throw new IOException("仓库目录不能是链接");
        long current = (long) call(page.vault(), "revision");
        if (current < page.revision() || (boolean) call(page.vault(), "isDirty")) return false;
        var saved = load(owner.resolve(page.number() + ".yml"));
        return saved.getInt("version") == 2 && page.player().toString().equals(saved.getString("owner"))
                && saved.getInt("number") == page.number() && saved.getInt("size") == page.size()
                && current == saved.getLong("revision", -1)
                && page.items().equals(contentHash(Base64.getDecoder().decode(saved.getString("contents-data", ""))))
                && current == (long) call(page.vault(), "revision") && !(boolean) call(page.vault(), "isDirty");
    }

    private static Object call(Object receiver, String method) throws ReflectiveOperationException {
        return receiver.getClass().getMethod(method).invoke(receiver);
    }

    private static YamlConfiguration load(Path file) throws Exception {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 8 * 1024 * 1024) {
            throw new IOException("无法核对仓库文件");
        }
        var yaml = new YamlConfiguration();
        yaml.loadFromString(Files.readString(file));
        return yaml;
    }
}
