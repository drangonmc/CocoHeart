package cn.hotcoco.cocoheart.verify;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** 只采样试验世界本身，不读取桌面或保存图片。客户端文件不变。 */
public final class ViewProbe {
    private static final AtomicBoolean waiting = new AtomicBoolean();

    public static void main(String[] args) throws Exception {
        if (!Files.isRegularFile(Path.of("flat-probe.trial")) || !args[args.length - 1].matches("127[.]0[.]0[.]1:[0-9]+")) {
            throw new IllegalStateException("local trial only");
        }
        Thread.ofPlatform().daemon().name("Local view probe").start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException done) {
                    return;
                }
                Minecraft game = Minecraft.getInstance();
                if (game != null && game.isRunning() && Files.exists(Path.of("done.trial"))) {
                    game.execute(game::stop);
                    return;
                }
                if (game != null && game.isRunning() && waiting.compareAndSet(false, true)) {
                    game.execute(() -> sample(game));
                }
            }
        });
        net.minecraft.client.main.Main.main(args);
    }

    private static void sample(Minecraft game) {
        if (game.level == null || game.player == null || game.gameRenderer == null) {
            waiting.set(false);
            return;
        }
        var camera = game.gameRenderer.mainCamera();
        var eye = camera.position();
        var direction = camera.forwardVector();
        if (camera.isInitialized() && eye.x() >= 795) {
            boolean cached = game.level.getChunkSource().getChunk(52, 0, ChunkStatus.FULL, false) != null;
            var target = Boolean.getBoolean("cocoheart.naturalTrial")
                    ? new net.minecraft.world.phys.AABB(854, 67, 6, 913, 74, 11)
                    : new net.minecraft.world.phys.AABB(841, -64, 6, 846, -63, 11);
            boolean inView = camera.getCullFrustum().isVisible(target);
            System.out.println("CAMERA " + System.currentTimeMillis() + " " + Math.round(camera.yRot())
                    + " " + Math.round(camera.xRot()) + " " + cached + " " + inView);
        }
        if (!camera.isInitialized() || direction.y() >= -.25 || eye.y() <= -63 || eye.x() < 795) {
            waiting.set(false);
            return;
        }
        if (Files.isRegularFile(Path.of("frame-check.trial"))) {
            waiting.set(false);
            return;
        }
        // 这张平坦图只有 Y=-64 的一层黄绿色混凝土，地面上表面在 -63。
        double length = (-63 - eye.y()) / direction.y();
        int x = (int) Math.floor(eye.x() + length * direction.x());
        int z = (int) Math.floor(eye.z() + length * direction.z());
        BlockPos target = new BlockPos(x, -64, z);
        var chunk = game.level.getChunkSource().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false);
        String block = chunk == null ? "absent" : chunk.getBlockState(target).is(Blocks.CONCRETE.lime())
                ? "lime" : chunk.getBlockState(target).isAir() ? "air" : "other";
        long node = SectionPos.asLong(x >> 4, -4, z >> 4);
        boolean visible = game.levelRenderer.visibleSections().stream().anyMatch(s -> s.getSectionNode() == node);
        boolean built = game.levelRenderer.isSectionCompiledAndVisible(target, 0);
        long now = System.currentTimeMillis();
        Screenshot.takeScreenshot(game.gameRenderer.mainRenderTarget(), image -> {
            try (image) {
                int green = 0;
                // 绕开十字准星，左右两侧各读 25 个像素。
                for (int side : new int[]{-1, 1}) {
                    for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) {
                        int color = image.getPixel(image.getWidth() / 2 + side * 19 + i, image.getHeight() / 2 + j);
                        int red = color >> 16 & 255, g = color >> 8 & 255, blue = color & 255;
                        if (g > red + 15 && g > blue + 25) green++;
                    }
                }
                System.out.println("GROUND " + now + " " + x + " " + z + " " + block + " " + visible + " "
                        + built + " " + green + " " + (System.currentTimeMillis() - now));
            } finally {
                waiting.set(false);
            }
        });
    }
}
