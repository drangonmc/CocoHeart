package cn.hotcoco.cocoheart.verify;

import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Util;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/** 每个采样框都单独还原视线，颜色回调只用冻结的帧信息，不再查询下一帧的世界。 */
public final class FramePixels {
    private static final AtomicBoolean busy = new AtomicBoolean();
    private static final boolean NATURAL = Boolean.getBoolean("cocoheart.naturalTrial");
    private static long frames;
    private static long next;
    private static final java.util.Map<Long, Integer> prepared = new java.util.HashMap<>();

    public static void reset() {
        prepared.clear();
    }

    public static float submitted(net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection section,
                                  long time, long duration) {
        float alpha = section.getVisibility(time, duration);
        prepared.put(section.getSectionNode(), Math.round(100 * alpha));
        return alpha;
    }

    private record Spot(int x, int y, String label, int cx, int cz, boolean visible, boolean compiled,
                        int fade, int light, boolean boundary, int neighbours, int drawFade) {}

    public static void capture() {
        long frame = ++frames;
        var game = Minecraft.getInstance();
        long now = System.nanoTime();
        if (now < next || game == null || game.level == null || game.player == null || game.gui.screen() != null
                || game.gui.overlay() != null) return;
        var render = game.gameRenderer.gameRenderState();
        var camera = render.levelRenderState.cameraRenderState;
        if (camera == null || !camera.initialized || camera.pos.x < 795 || camera.xRot < 20 || !busy.compareAndSet(false, true)) return;
        next = now + 95_000_000L;
        var target = game.gameRenderer.mainRenderTarget();
        int w = target.width, h = target.height;
        var inverse = new Matrix4f(camera.projectionMatrix).mul(camera.viewRotationMatrix).invert();
        long stamp = System.currentTimeMillis();
        long fadeTime = Util.toMillis(render.optionsRenderState.chunkSectionFadeInTime);
        var spots = new ArrayList<Spot>();
        for (int[] p : new int[][]{{w/2-19,h/2}, {w/2+19,h/2}, {w/4,h*3/4}, {w/2,h*3/4}, {w*3/4,h*3/4}}) {
            spots.add(observe(game, inverse, camera.pos, w, h, p[0], p[1], fadeTime));
        }
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                int spot = 0;
                if (image.getWidth() != w || image.getHeight() != h) throw new IllegalStateException("window resized");
                for (var p : spots) {
                    int red = 0, green = 0, blue = 0, lime = 0;
                    for (int i = -2; i <= 2; i++) for (int j = -2; j <= 2; j++) {
                        int color = image.getPixel(p.x + i, p.y + j);
                        int r = color >> 16 & 255, g = color >> 8 & 255, b = color & 255;
                        red += r; green += g; blue += b;
                        if (g > r + 15 && g > b + 25) lime++;
                    }
                    System.out.println("FRAME_PROBE " + frame + " " + stamp + " " + (spot++) + " " + p.cx + " " + p.cz
                            + " " + p.label + " " + p.visible + " " + p.compiled + " " + p.fade + " " + p.light
                            + " " + p.boundary + " " + lime + " " + red/25 + " " + green/25 + " " + blue/25
                            + " " + (System.currentTimeMillis()-stamp) + " " + fadeTime + " " + p.neighbours + " " + p.drawFade);
                }
            } finally {
                busy.set(false);
            }
        });
    }

    private static Spot observe(Minecraft game, Matrix4f inverse, Vec3 eye, int w, int h, int x, int y, long fadeTime) {
        int cx = 0, cz = 0, light = -1, fade = -1, neighbours = 0, drawFade = -1;
        boolean boundary = false, visible = false, built = false;
        int sectionY = Integer.MIN_VALUE;
        String label = null;
        // 先算中心，再检查框内其他 24 个像素，不能只靠四角推测阶梯遮挡。
        for (int n = 0; n < 25; n++) {
            int point = (n + 12) % 25;
            int[] offset = {point % 5 - 2, point / 5 - 2};
            var ray = new Vector4f((x+offset[0]+.5f)*2/w-1, 1-(y+offset[1]+.5f)*2/h, .5f, 1).mul(inverse);
            if (ray.w != 0) ray.div(ray.w);
            if (ray.y >= 0) return new Spot(x,y,"outside",0,0,false,false,-1,-1,true,0,-1);
            double scale = (-63 - eye.y) / ray.y;
            var floor = new Vec3(eye.x + scale*ray.x, -63, eye.z + scale*ray.z);
            var pos = BlockPos.containing(floor.x, -64, floor.z);
            // 必须沿原射线越过地面。垂直下移终点会把相邻区块错算到近处。
            var end = floor.add(floor.subtract(eye).normalize().scale(.25));
            var hit = game.level.clip(new ClipContext(eye, end, ClipContext.Block.VISUAL,
                    ClipContext.Fluid.NONE, game.player));
            if (hit.getType() == HitResult.Type.BLOCK) pos = hit.getBlockPos();
            int a = pos.getX() >> 4, b = pos.getZ() >> 4;
            var chunk = game.level.getChunkSource().getChunk(a, b, ChunkStatus.FULL, false);
            String kind;
            if (NATURAL && hit.getType() != HitResult.Type.BLOCK) {
                // 自然地形没有固定的地面高度，未命中时不可把射线末端当作目标区块。
                kind = "unresolved";
                chunk = null;
            } else if (chunk == null) kind = "absent";
            else {
                if (NATURAL) kind = "natural";
                else if (chunk.getBlockState(pos).is(Blocks.CONCRETE.red())) kind = "occluded";
                else if (chunk.getBlockState(pos).is(Blocks.CONCRETE.lime())) kind = pos.getY() > -64 ? "ridge" : "lime";
                else kind = chunk.getBlockState(pos).isAir() ? "air" : "other";
            }
            if (label != null) {
                if (a != cx || b != cz || (pos.getY() >> 4) != sectionY || !kind.equals(label)) boundary = true;
                continue;
            }
            label = kind; cx = a; cz = b; sectionY = pos.getY() >> 4;
            if (chunk != null) {
                long key = SectionPos.asLong(cx, pos.getY() >> 4, cz);
                drawFade = prepared.getOrDefault(key, -1);
                for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                    if ((dx != 0 || dz != 0) && game.level.getChunkSource()
                            .getChunk(cx + dx, cz + dz, ChunkStatus.FULL, false) != null) neighbours++;
                }
                for (var section : game.levelRenderer.visibleSections()) {
                    if (section.getSectionNode() == key) {
                        visible = true;
                        fade = Math.round(100 * section.getVisibility(Util.getMillis(), fadeTime));
                        break;
                    }
                }
                built = game.levelRenderer.isSectionCompiledAndVisible(pos, 0);
                light = game.level.getMaxLocalRawBrightness(pos.above());
            }
        }
        return new Spot(x,y,label,cx,cz,visible,built,fade,light,boundary,neighbours,drawFade);
    }
}
