package com.gtnhrts.ui.glass;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import org.lwjgl.opengl.GL11;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 基于 Java2D + Minecraft {@code TextureUtil} 构建、并以单个 {@link Tessellator#startDrawingQuads()} 精灵
 * 绘制的清晰 2x Hi-DPI 抗锯齿矢量图标缓存。
 *
 * <p>100% 原生兼容 OpenGL 与 Angelica Vulkan（{@code SDL_GPU}），零 Skija/JNI 依赖，
 * 支持任意角度平滑旋转（例如 TRM-UI {@code 0° <-> 180°} 下拉箭头过渡）。</p>
 */
public final class RtsIcons {

    public enum Icon {
        HOME, AI_SPARK, CRAFTING, BLUEPRINTS, STORAGE, LINES,
        SPECIAL_LEAF, ORESIM, TINKERS, WORLD,
        PLAY, PAUSE, CLOCK, WARNING, FLUID, STOP, RESUME, BOLT, SEARCH,
        MENU, CHEVRON_LEFT, CHEVRON_RIGHT, CHEVRON_DOWN, SETTINGS, PALETTE, CUBE_3D,
        ISLAND_DOT, CLOSE, CHECK, PLUS, MINUS, MUSIC, SUN, MOON,
        TARGET, TRASH, EDIT, REFRESH, SAVE, FOLDER, FILTER, FIT, MORE, LOCK, UNLOCK,
        TREE, LIST, SEND, COPY, DOCK, ROTATE, BAN, COLLAPSE, EXPAND, PIN, DOWNLOAD, HEART
    }

    private static final int SPRITE_PX = 64;
    private static final Map<Icon, Integer> ICON_TEXTURES = new EnumMap<>(Icon.class);
    private static final ConcurrentHashMap<Icon, BufferedImage> CPU_IMAGES = new ConcurrentHashMap<>(32);

    private RtsIcons() {}

    public static void draw(Icon icon, double cx, double cy, double size, int argb) {
        drawRotated(icon, cx, cy, size, argb, 0.0f);
    }

    /** 围绕中心顺时针旋转 {@code degrees} 度，绘制清晰的缓存矢量图标。 */
    public static void drawRotated(Icon icon, double cx, double cy, double size, int argb, float degrees) {
        if (icon == null || size <= 1.0 || LiquidGlassRenderer.currentAlpha() <= 0.004f) return;
        int col = LiquidGlassRenderer.modulateAlpha(argb);
        int alpha = (col >>> 24) & 0xFF;
        if (alpha <= 1) return;

        int texId = getIconTexture(icon);
        if (texId == 0) return;

        float a = alpha / 255.0f;
        float r = ((col >> 16) & 0xFF) / 255.0f;
        float g = ((col >> 8) & 0xFF) / 255.0f;
        float b = (col & 0xFF) / 255.0f;

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
        GL11.glColor4f(r, g, b, a);

        // 精灵画布在单位图标四周留有少量内边距，防止笔触端帽与旋转时发生裁切
        double half = size * 0.56;
        double cos = 1.0;
        double sin = 0.0;
        if (Math.abs(degrees) > 0.25f) {
            double rad = Math.toRadians(degrees);
            cos = Math.cos(rad);
            sin = Math.sin(rad);
        }

        // 屏幕空间（Y 轴向下，顺时针为正角度）下围绕 (cx, cy) 的四个顶点
        double dx0 = -half, dy0 = -half;
        double dx1 = half,  dy1 = -half;
        double dx2 = half,  dy2 = half;
        double dx3 = -half, dy3 = half;

        double x0 = cx + dx0 * cos - dy0 * sin, y0 = cy + dx0 * sin + dy0 * cos;
        double x1 = cx + dx1 * cos - dy1 * sin, y1 = cy + dx1 * sin + dy1 * cos;
        double x2 = cx + dx2 * cos - dy2 * sin, y2 = cy + dx2 * sin + dy2 * cos;
        double x3 = cx + dx3 * cos - dy3 * sin, y3 = cy + dx3 * sin + dy3 * cos;

        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.addVertexWithUV(x3, y3, 0.0, 0.0, 1.0);
        t.addVertexWithUV(x2, y2, 0.0, 1.0, 1.0);
        t.addVertexWithUV(x1, y1, 0.0, 1.0, 0.0);
        t.addVertexWithUV(x0, y0, 0.0, 0.0, 0.0);
        t.draw();

        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    /** 在后台纯 CPU 预光栅化全部 31 个矢量图标（零 OpenGL 调用；线程安全且支持无头测试）。 */
    public static int prewarmAllCpu() {
        int count = 0;
        for (Icon icon : Icon.values()) {
            if (!CPU_IMAGES.containsKey(icon)) {
                CPU_IMAGES.put(icon, rasterizeIcon(icon));
                count++;
            }
        }
        return count;
    }

    /** 当仍有预光栅化图标等待渲染线程按预算上传至 GPU 时返回 true。 */
    static boolean hasPendingGpuUploads() {
        return !CPU_IMAGES.isEmpty();
    }

    /** 仅限渲染线程：在 {@code deadlineNs} 时间预算内将预光栅化矢量图标上传至 GL。 */
    static int uploadPendingBudgeted(long deadlineNs) {
        int uploaded = 0;
        for (Iterator<Map.Entry<Icon, BufferedImage>> it = CPU_IMAGES.entrySet().iterator(); it.hasNext(); ) {
            if (uploaded > 0 && System.nanoTime() >= deadlineNs) return uploaded;
            Map.Entry<Icon, BufferedImage> e = it.next();
            Icon icon = e.getKey();
            BufferedImage img = CPU_IMAGES.remove(icon);
            if (img != null && !ICON_TEXTURES.containsKey(icon)) {
                int texId = LiquidGlassRenderer.uploadWhiteAlphaTexture(img);
                ICON_TEXTURES.put(icon, texId);
                uploaded++;
            }
        }
        return uploaded;
    }

    private static int getIconTexture(Icon icon) {
        Integer existing = ICON_TEXTURES.get(icon);
        if (existing != null) return existing;

        BufferedImage img = CPU_IMAGES.remove(icon);
        if (img == null) {
            img = rasterizeIcon(icon);
        }
        int texId = LiquidGlassRenderer.uploadWhiteAlphaTexture(img);
        ICON_TEXTURES.put(icon, texId);
        return texId;
    }

    /** 光栅化清晰的透明底纯白 64×64 抗锯齿图标图像（同样可在无头测试中安全调用）。 */
    static BufferedImage rasterizeIcon(Icon icon) {
        // The supplied masks use the same white-alpha upload and theme tint as the built-in symbols.
        String resource = "/assets/gtnhrts/textures/gui/commander/" + icon.name().toLowerCase(java.util.Locale.ROOT) + ".png";
        try (var input = RtsIcons.class.getResourceAsStream(resource)) {
            if (input != null) {
                var sprite = javax.imageio.ImageIO.read(input);
                if (sprite != null) return sprite;
            }
        } catch (java.io.IOException ignored) {
            // Keep the vector fallback for a missing or unreadable sprite.
        }
        BufferedImage img = new BufferedImage(SPRITE_PX, SPRITE_PX, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(Color.WHITE);

        double cx = SPRITE_PX * 0.5;
        double cy = SPRITE_PX * 0.5;
        double s = SPRITE_PX * 0.42; // 留出干净边距，确保线条端帽与转角绝不触碰精灵贴图边缘
        float sw = (float) (s * 0.21);
        g.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

        switch (icon) {
            case TARGET, TRASH, EDIT, REFRESH, SAVE, FOLDER, FILTER, FIT, MORE, LOCK, UNLOCK,
                    TREE, LIST, SEND, COPY, DOCK, ROTATE, BAN, COLLAPSE, EXPAND, PIN, DOWNLOAD, HEART -> {
                g.scale(SPRITE_PX / 24.0, SPRITE_PX / 24.0);
                g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                drawActionIcon(g, icon);
            }
            case FLUID -> {
                var drop = new Path2D.Double();
                drop.moveTo(cx, cy - s * .93);
                drop.curveTo(cx - s * .2, cy - s * .46, cx - s * .69, cy - s * .02, cx - s * .69, cy + s * .26);
                drop.curveTo(cx - s * .69, cy + s * 1.11, cx + s * .69, cy + s * 1.11, cx + s * .69, cy + s * .26);
                drop.curveTo(cx + s * .69, cy - s * .02, cx + s * .2, cy - s * .46, cx, cy - s * .93);
                g.draw(drop);
            }
            case WARNING -> {
                var path = new Path2D.Double();
                path.moveTo(cx, cy - s * .86);
                path.lineTo(cx + s * .9, cy + s * .74);
                path.lineTo(cx - s * .9, cy + s * .74);
                path.closePath();
                g.draw(path);
                g.draw(new Line2D.Double(cx, cy - s * .22, cx, cy + s * .05));
                g.fill(new java.awt.geom.Ellipse2D.Double(cx - sw / 2, cy + s * .24, sw, sw));
            }
            case HOME -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx - s * 0.85, cy - s * 0.05);
                p.lineTo(cx, cy - s * 0.85);
                p.lineTo(cx + s * 0.85, cy - s * 0.05);
                p.moveTo(cx - s * 0.62, cy - s * 0.15);
                p.lineTo(cx - s * 0.62, cy + s * 0.78);
                p.lineTo(cx + s * 0.62, cy + s * 0.78);
                p.lineTo(cx + s * 0.62, cy - s * 0.15);
                g.draw(p);
            }
            case AI_SPARK -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx, cy - s * 0.92);
                p.lineTo(cx + s * 0.24, cy - s * 0.24);
                p.lineTo(cx + s * 0.92, cy);
                p.lineTo(cx + s * 0.24, cy + s * 0.24);
                p.lineTo(cx, cy + s * 0.92);
                p.lineTo(cx - s * 0.24, cy + s * 0.24);
                p.lineTo(cx - s * 0.92, cy);
                p.lineTo(cx - s * 0.24, cy - s * 0.24);
                p.closePath();
                g.fill(p);
            }
            case CRAFTING -> {
                for (int row = -1; row <= 1; row++) {
                    for (int col = -1; col <= 1; col++) {
                        g.fill(new Rectangle2D.Double(cx + (col * 0.62 - 0.22) * s,
                                cy + (row * 0.62 - 0.22) * s, 0.44 * s, 0.44 * s));
                    }
                }
            }
            case MENU -> {
                for (int i = -1; i <= 1; i++) {
                    double ly = cy + i * s * 0.52;
                    g.draw(new Line2D.Double(cx - s * 0.75, ly, cx + s * 0.75, ly));
                }
            }
            case BLUEPRINTS -> {
                g.draw(new Rectangle2D.Double(cx - s * 0.72, cy - s * 0.72, s * 1.44, s * 1.44));
                g.draw(new Line2D.Double(cx - s * 0.72, cy - s * 0.15, cx + s * 0.72, cy - s * 0.15));
                g.draw(new Line2D.Double(cx - s * 0.10, cy - s * 0.15, cx - s * 0.10, cy + s * 0.72));
            }
            case STORAGE -> {
                g.draw(new Rectangle2D.Double(cx - s * 0.75, cy - s * 0.62, s * 1.50, s * 1.24));
                g.draw(new Line2D.Double(cx - s * 0.75, cy - s * 0.12, cx + s * 0.75, cy - s * 0.12));
                g.draw(new Line2D.Double(cx - s * 0.22, cy + s * 0.18, cx + s * 0.22, cy + s * 0.18));
            }
            case LINES -> {
                drawCircle(g, cx - s * 0.55, cy - s * 0.45, s * 0.24, false);
                drawCircle(g, cx + s * 0.55, cy - s * 0.45, s * 0.24, false);
                drawCircle(g, cx, cy + s * 0.55, s * 0.24, false);
                g.draw(new Line2D.Double(cx - s * 0.35, cy - s * 0.28, cx, cy + s * 0.30));
                g.draw(new Line2D.Double(cx + s * 0.35, cy - s * 0.28, cx, cy + s * 0.30));
            }
            case SPECIAL_LEAF -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx, cy - s * 0.85);
                p.lineTo(cx + s * 0.65, cy - s * 0.15);
                p.lineTo(cx + s * 0.45, cy + s * 0.58);
                p.lineTo(cx, cy + s * 0.78);
                p.lineTo(cx - s * 0.45, cy + s * 0.58);
                p.lineTo(cx - s * 0.65, cy - s * 0.15);
                p.closePath();
                g.draw(p);
                g.draw(new Line2D.Double(cx, cy - s * 0.38, cx, cy + s * 0.85));
            }
            case ORESIM -> {
                drawCircle(g, cx, cy, s * 0.78, false);
                drawCircle(g, cx, cy, s * 0.34, false);
                g.draw(new Line2D.Double(cx, cy - s * 0.92, cx, cy - s * 0.52));
                g.draw(new Line2D.Double(cx, cy + s * 0.52, cx, cy + s * 0.92));
                g.draw(new Line2D.Double(cx - s * 0.92, cy, cx - s * 0.52, cy));
                g.draw(new Line2D.Double(cx + s * 0.52, cy, cx + s * 0.92, cy));
            }
            case TINKERS -> {
                g.draw(new Line2D.Double(cx - s * 0.65, cy + s * 0.65, cx + s * 0.35, cy - s * 0.35));
                g.draw(new Line2D.Double(cx - s * 0.05, cy - s * 0.75, cx + s * 0.75, cy + s * 0.05));
            }
            case WORLD -> {
                drawCircle(g, cx, cy, s * 0.78, false);
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx, cy - s * 0.56);
                p.lineTo(cx + s * 0.24, cy + s * 0.06);
                p.lineTo(cx - s * 0.24, cy + s * 0.06);
                p.closePath();
                g.fill(p);
            }
            case CLOCK -> {
                g.draw(new Ellipse2D.Double(cx - s * .78, cy - s * .78, s * 1.56, s * 1.56));
                Path2D.Double hands = new Path2D.Double();
                hands.moveTo(cx, cy - s * .46);
                hands.lineTo(cx, cy);
                hands.lineTo(cx + s * .34, cy + s * .15);
                g.draw(hands);
            }
            case PLAY -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx - s * 0.38, cy - s * 0.62);
                p.lineTo(cx - s * 0.38, cy + s * 0.62);
                p.lineTo(cx + s * 0.64, cy);
                p.closePath();
                g.fill(p);
            }
            case PAUSE -> {
                g.fill(new Rectangle2D.Double(cx - s * 0.52, cy - s * 0.58, s * 0.36, s * 1.16));
                g.fill(new Rectangle2D.Double(cx + s * 0.16, cy - s * 0.58, s * 0.36, s * 1.16));
            }
            case STOP -> g.fill(new Rectangle2D.Double(cx - s * 0.48, cy - s * 0.48, s * 0.96, s * 0.96));
            case RESUME -> {
                g.draw(new Arc2D.Double(cx - s * 0.68, cy - s * 0.68, s * 1.36, s * 1.36, -45.0, -275.0, Arc2D.OPEN));
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx + s * 0.45, cy - s * 0.85);
                p.lineTo(cx + s * 0.72, cy - s * 0.28);
                p.lineTo(cx + s * 0.18, cy - s * 0.35);
                p.closePath();
                g.fill(p);
            }
            case BOLT -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx + s * 0.18, cy - s * 0.82);
                p.lineTo(cx - s * 0.42, cy + s * 0.05);
                p.lineTo(cx + s * 0.06, cy + s * 0.05);
                p.lineTo(cx - s * 0.18, cy + s * 0.82);
                g.draw(p);
            }
            case SEARCH -> {
                drawCircle(g, cx - s * 0.18, cy - s * 0.18, s * 0.54, false);
                g.draw(new Line2D.Double(cx + s * 0.22, cy + s * 0.22, cx + s * 0.76, cy + s * 0.76));
            }
            case CHEVRON_LEFT -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx + s * 0.28, cy - s * 0.56);
                p.lineTo(cx - s * 0.28, cy);
                p.lineTo(cx + s * 0.28, cy + s * 0.56);
                g.draw(p);
            }
            case CHEVRON_RIGHT -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx - s * 0.28, cy - s * 0.56);
                p.lineTo(cx + s * 0.28, cy);
                p.lineTo(cx - s * 0.28, cy + s * 0.56);
                g.draw(p);
            }
            case CHEVRON_DOWN -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx - s * 0.54, cy - s * 0.22);
                p.lineTo(cx, cy + s * 0.34);
                p.lineTo(cx + s * 0.54, cy - s * 0.22);
                g.draw(p);
            }
            case SETTINGS -> {
                drawCircle(g, cx, cy, s * 0.52, false);
                for (int i = 0; i < 6; i++) {
                    double ang = (Math.PI * 2.0 * i) / 6.0;
                    g.draw(new Line2D.Double(
                            cx + Math.cos(ang) * s * 0.56, cy + Math.sin(ang) * s * 0.56,
                            cx + Math.cos(ang) * s * 0.88, cy + Math.sin(ang) * s * 0.88));
                }
            }
            case PALETTE -> {
                drawCircle(g, cx, cy, s * 0.74, false);
                drawCircle(g, cx - s * 0.28, cy - s * 0.16, s * 0.14, true);
                drawCircle(g, cx + s * 0.18, cy - s * 0.28, s * 0.14, true);
                drawCircle(g, cx + s * 0.30, cy + s * 0.16, s * 0.14, true);
            }
            case CUBE_3D -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx, cy - s * 0.82);
                p.lineTo(cx + s * 0.74, cy - s * 0.38);
                p.lineTo(cx + s * 0.74, cy + s * 0.38);
                p.lineTo(cx, cy + s * 0.82);
                p.lineTo(cx - s * 0.74, cy + s * 0.38);
                p.lineTo(cx - s * 0.74, cy - s * 0.38);
                p.closePath();
                g.draw(p);
                g.draw(new Line2D.Double(cx, cy, cx, cy + s * 0.82));
                g.draw(new Line2D.Double(cx, cy, cx + s * 0.74, cy - s * 0.38));
                g.draw(new Line2D.Double(cx, cy, cx - s * 0.74, cy - s * 0.38));
            }
            case ISLAND_DOT -> {
                drawCircle(g, cx, cy, s * 0.65, false);
                drawCircle(g, cx, cy, s * 0.24, true);
            }
            case CLOSE -> {
                g.draw(new Line2D.Double(cx - s * 0.55, cy - s * 0.55, cx + s * 0.55, cy + s * 0.55));
                g.draw(new Line2D.Double(cx + s * 0.55, cy - s * 0.55, cx - s * 0.55, cy + s * 0.55));
            }
            case CHECK -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx - s * 0.62, cy + s * 0.04);
                p.lineTo(cx - s * 0.14, cy + s * 0.54);
                p.lineTo(cx + s * 0.68, cy - s * 0.48);
                g.draw(p);
            }
            case PLUS -> {
                g.draw(new Line2D.Double(cx - s * 0.58, cy, cx + s * 0.58, cy));
                g.draw(new Line2D.Double(cx, cy - s * 0.58, cx, cy + s * 0.58));
            }
            case MINUS -> g.draw(new Line2D.Double(cx - s * 0.58, cy, cx + s * 0.58, cy));
            case MUSIC -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(cx - s * 0.28, cy + s * 0.52);
                p.lineTo(cx - s * 0.28, cy - s * 0.58);
                p.lineTo(cx + s * 0.56, cy - s * 0.74);
                p.lineTo(cx + s * 0.56, cy + s * 0.34);
                g.draw(p);
                drawCircle(g, cx - s * 0.42, cy + s * 0.54, s * 0.20, true);
                drawCircle(g, cx + s * 0.42, cy + s * 0.36, s * 0.20, true);
            }
            case SUN -> {
                drawCircle(g, cx, cy, s * 0.40, false);
                for (int i = 0; i < 8; i++) {
                    double ang = (Math.PI * 2.0 * i) / 8.0;
                    g.draw(new Line2D.Double(
                            cx + Math.cos(ang) * s * 0.62, cy + Math.sin(ang) * s * 0.62,
                            cx + Math.cos(ang) * s * 0.88, cy + Math.sin(ang) * s * 0.88));
                }
            }
            case MOON -> {
                g.draw(new Arc2D.Double(cx - s * 0.72, cy - s * 0.72, s * 1.44, s * 1.44, -45.0, -225.0, Arc2D.OPEN));
                g.draw(new Arc2D.Double(cx - s * 0.26, cy - s * 0.68, s * 1.08, s * 1.08, -115.0, -140.0, Arc2D.OPEN));
            }
        }
        g.dispose();
        return img;
    }

    // 统一以 24 × 24 为画布，折线与圆弧只在首次生成图标时绘制。
    private static void line(Graphics2D g, int... points) {
        Path2D.Double p = new Path2D.Double();
        p.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) p.lineTo(points[i], points[i + 1]);
        g.draw(p);
    }

    private static void drawActionIcon(Graphics2D g, Icon icon) {
        switch (icon) {
            case TARGET -> {
                g.drawOval(5, 5, 14, 14);
                g.fillOval(10, 10, 4, 4);
                line(g, 2,12, 6,12);
                line(g, 18,12, 22,12);
                line(g, 12,2, 12,6);
                line(g, 12,18, 12,22);
            }
            case TRASH -> {
                line(g, 3,6, 21,6);
                line(g, 9,5, 9,3, 15,3, 15,5);
                line(g, 5,6, 7,21, 17,21, 19,6);
                line(g, 10,10, 10,17);
                line(g, 14,10, 14,17);
            }
            case EDIT -> {
                line(g, 3,21, 4,16, 17,3, 21,7, 8,20, 3,21);
                line(g, 14,6, 18,10);
            }
            case REFRESH -> {
                g.drawArc(4,4,16,16, 35,125);
                g.drawArc(4,4,16,16, 215,125);
                line(g, 15,8, 20,8, 20,3);
                line(g, 4,21, 4,16, 9,16);
            }
            case SAVE -> {
                line(g, 4,3, 16,3, 21,8, 21,21, 3,21, 3,3, 4,3);
                line(g, 8,4, 8,9, 15,9, 15,4);
                line(g, 7,21, 7,14, 17,14, 17,21);
            }
            case FOLDER -> line(g, 3,5, 10,5, 13,8, 21,8, 21,19, 3,19, 3,5);
            case FILTER -> line(g, 3,4, 21,4, 14,12, 14,19, 10,21, 10,12, 3,4);
            case FIT -> {
                for (int i = 0; i < 4; i++) {
                    line(g, 9,4, 4,4, 4,9);
                    g.rotate(Math.PI / 2, 12, 12);
                }
            }
            case MORE -> {
                for (int i = 3; i <= 17; i += 7) g.fillOval(i,10,4,4);
            }
            case LOCK, UNLOCK -> {
                g.drawRoundRect(5,10,14,11,3,3);
                g.drawArc(8,3,8,8,0,180);
                line(g, 8,7, 8,10);
                if (icon == Icon.LOCK) line(g, 16,7, 16,10);
                line(g, 12,15, 12,17);
            }
            case TREE -> {
                g.drawRect(9,3,6,5);
                line(g, 12,8, 12,12);
                line(g, 6,16, 6,12, 18,12, 18,16);
                g.drawRect(3,16,6,5);
                g.drawRect(15,16,6,5);
            }
            case LIST -> {
                for (int i = 5; i <= 19; i += 7) {
                    line(g, 4,i, 5,i);
                    line(g, 10,i, 20,i);
                }
            }
            case SEND -> {
                line(g, 3,10, 21,3, 14,21, 11,13, 3,10);
                line(g, 11,13, 20,4);
            }
            case COPY -> {
                g.drawRoundRect(8,8,13,13,2,2);
                line(g, 4,16, 3,16, 3,3, 16,3, 16,4);
            }
            case DOCK -> {
                g.drawRoundRect(2,4,20,16,3,3);
                line(g, 7,4, 7,20);
                line(g, 17,4, 17,20);
            }
            case ROTATE -> {
                g.drawArc(4,4,16,16, 0,310);
                line(g, 16,9, 20,13, 23,9);
            }
            case BAN -> {
                g.drawOval(3,3,18,18);
                line(g, 6,6, 18,18);
            }
            case COLLAPSE, EXPAND -> {
                int dy = icon == Icon.COLLAPSE ? 5 : -5;
                line(g, 6,6-dy/2, 12,6+dy/2, 18,6-dy/2);
                line(g, 6,18+dy/2, 12,18-dy/2, 18,18+dy/2);
            }
            case PIN -> {
                line(g, 14,3, 21,10, 17,11, 14,15, 14,19, 5,10, 9,10, 13,7, 14,3);
                line(g, 9,15, 3,21);
            }
            case DOWNLOAD -> {
                line(g, 12,3, 12,15);
                line(g, 7,10, 12,15, 17,10);
                line(g, 3,16, 3,20, 21,20, 21,16);
            }
            case HEART -> {
                Path2D.Double p = new Path2D.Double();
                p.moveTo(12, 20);
                p.curveTo(5, 15.2, 3, 11.4, 3, 8.2);
                p.curveTo(3, 5.2, 5.4, 3.2, 8.2, 3.2);
                p.curveTo(10, 3.2, 11.3, 4.2, 12, 5.6);
                p.curveTo(12.7, 4.2, 14, 3.2, 15.8, 3.2);
                p.curveTo(18.6, 3.2, 21, 5.2, 21, 8.2);
                p.curveTo(21, 11.4, 19, 15.2, 12, 20);
                p.closePath();
                g.draw(p);
            }
            default -> throw new IllegalArgumentException(icon.name());
        }
    }

    private static void drawCircle(Graphics2D g, double cx, double cy, double r, boolean fill) {
        Ellipse2D.Double e = new Ellipse2D.Double(cx - r, cy - r, r * 2.0, r * 2.0);
        if (fill) g.fill(e);
        else g.draw(e);
    }
}
