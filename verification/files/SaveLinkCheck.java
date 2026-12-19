package cn.hotcoco.cocoheart.verify;

import cn.hotcoco.cocoheart.storage.SaveFile;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 只对临时目录验证指向离线存储的文件不能被当成新档。 */
public final class SaveLinkCheck {
    public static void main(String[] args) throws Exception {
        var dir = Files.createTempDirectory(Path.of("."), "save-link-");
        var path = dir.resolve("player.dat");
        var old = Files.writeString(dir.resolve("player.dat_old"), "confirmed");
        var referenced = dir.resolve("offline.dat");
        try {
            Files.createSymbolicLink(path, referenced.getFileName());
        } catch (UnsupportedOperationException | IOException denied) {
            System.out.println("SAVE_LINK_SKIPPED " + denied.getClass().getSimpleName());
            return;
        }
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1) Files.writeString(referenced, "elsewhere");
            boolean[] attempted = {false};
            try {
                SaveFile.replaceKeepingBackup(path, old, p -> {
                    attempted[0] = true;
                    Files.writeString(p, "changed");
                });
                throw new AssertionError("link replaced");
            } catch (IOException expected) {
                if (attempted[0] || !Files.isSymbolicLink(path) || !Files.readString(old).equals("confirmed")
                        || (pass == 0 ? Files.exists(referenced) : !Files.readString(referenced).equals("elsewhere"))) {
                    throw new AssertionError("not stopped before writing", expected);
                }
            }
        }
        var fresh = dir.resolve("new.dat");
        SaveFile.replace(fresh, p -> Files.writeString(p, "ok"));
        if (!Files.readString(fresh).equals("ok")) throw new AssertionError("normal new file");
        System.out.println("SAVE_LINK_OK offline=preserved existing=preserved regular=created");
    }
}
