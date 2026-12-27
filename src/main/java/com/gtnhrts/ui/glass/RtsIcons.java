package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/**
 * 由当前风格选择独立的像素图集或 CozyUI+ 原图，支持 F3+T 热重载。
 *
 * <p>当原图缺失或无法上传时，保留原有的单色与双层线性图标：
 * <ul>
 *   <li>笔画 2 单位粗，平头端点（{@code CAP_BUTT}）、尖角连接（{@code JOIN_MITER}，limit 2），45° 斜切；</li>
 *   <li>优先读取 {@code assets/gtnhrts/textures/gui/commander/<name>.png}（支持资源包 F3+T 热重载），
 *       缺图时无声回退到 Java2D 程序绘制；</li>
 *   <li>支持双层绘制 {@link #drawDual(Icon, double, double, double, int, int)}：强调层独立缓存为第二张纹理，
 *       仅调用 {@link #draw} 时自动合并成单色画出。</li>
 * </ul></p>
 */
public final class RtsIcons {

    public enum Icon {
        // 既有核心图标（保留原枚举名）
        HOME, AI_SPARK, CRAFTING, BLUEPRINTS, STORAGE, LINES,
        SPECIAL_LEAF, ORESIM, TINKERS, WORLD,
        PLAY, PAUSE, CLOCK, WARNING, FLUID, STOP, RESUME, BOLT, SEARCH,
        MENU, CHEVRON_LEFT, CHEVRON_RIGHT, CHEVRON_DOWN, SETTINGS, PALETTE, CUBE_3D,
        ISLAND_DOT, CLOSE, CHECK, PLUS, MINUS, MUSIC, SUN, MOON,
        TARGET, TRASH, EDIT, REFRESH, SAVE, FOLDER, FILTER, FIT, MORE, LOCK, UNLOCK,
        TREE, LIST, SEND, COPY, DOCK, ROTATE, BAN, COLLAPSE, EXPAND, PIN, DOWNLOAD, HEART,

        // 导航与顶栏新增
        WORKAREA, TOOLBOX, SEARCH_GLOBAL, TASK, BACK, CHEVRON_UP,

        // 动作新增
        QUEUE_ADD, QUEUE_NEXT, SCAN_STORAGE, SORT, PATTERN,

        // 视图与信息新增
        STEPS, MATERIALS, ERROR, INFO, ITEM, EYE,

        // 工作区与设备类型新增
        MACHINE, MULTIBLOCK, STEAM, FURNACE, CRAFT_TABLE,
        TANK, DRAWER, BARREL, ME_NETWORK, WORK_RANGE, CLAIM,
        LINE_CONTINUOUS, LINE_AREA, WRENCH,

        // 设置分组新增
        ISLAND, ROUTE, SPEAKER, KEYBOARD, SERVER,

        // 任务浮窗新增
        FPS, PING,

        // 俯视建造：模式、工具与顶栏
        MODE_INTERACT, MODE_LINK, MODE_FUNNEL,
        PROJECTION, CULL, DEMOLISH, REGION, NAVIGATE,
        CHUNK_VIEW, DEVELOPER, FILTER_BLOCK, GUIDE, OPERATING_MODE, QUEST_DETECT, QUICK_BUILD, ULTIMINE,

        // 俯视建造：13 种等轴线框形状
        SHAPE_SINGLE, SHAPE_LINE, SHAPE_WALL, SHAPE_SURFACE, SHAPE_BOX,
        SHAPE_ROUND, SHAPE_CYLINDER, SHAPE_BALL, SHAPE_CHAIN, SHAPE_STAIR,
        SHAPE_TREE_FELL, SHAPE_FILL_LAKE, SHAPE_FILL_CAVE
    }

    public static final int SPRITE_PX = 64;
    private static final float STROKE_W = 2.0f;
    private static final BasicStroke MAIN_STROKE = new BasicStroke(STROKE_W, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 2.0f);
    private static final BasicStroke THIN_STROKE = new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 2.0f);
    private static final BasicStroke DASH_STROKE = new BasicStroke(1.6f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 2.0f,
            new float[] { 2.4f, 2.0f }, 0.0f);

    private static final Map<Icon, Integer> MERGED_TEXTURES = new EnumMap<>(Icon.class);
    private static final Map<Icon, Integer> BASE_TEXTURES = new EnumMap<>(Icon.class);
    private static final Map<Icon, Integer> ACCENT_TEXTURES = new EnumMap<>(Icon.class);
    private static boolean reloadListenerRegistered;

    private RtsIcons() {}

    /** 清空所有缓存纹理（供资源包 F3+T 热重载调用）。 */
    public static void clearCache() {
        deleteTextureMap(MERGED_TEXTURES);
        deleteTextureMap(BASE_TEXTURES);
        deleteTextureMap(ACCENT_TEXTURES);
        CozyIcons.clear();
        ForgeIcons.clear();
    }

    private static void deleteTextureMap(Map<Icon, Integer> map) {
        for (Integer id : map.values()) {
            if (id != null && id > 0) {
                try { TextureUtil.deleteTexture(id); } catch (Throwable ignored) {}
            }
        }
        map.clear();
    }

    static void ensureReloadListener() {
        if (reloadListenerRegistered) return;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.getResourceManager() instanceof IReloadableResourceManager) {
                ((IReloadableResourceManager) mc.getResourceManager()).registerReloadListener(
                        (IResourceManager mgr) -> {
                            // 注册时立即回调一次，不能在此时丢弃后台刚刚预热的图集。
                            if (reloadListenerRegistered) clearCache();
                        });
                reloadListenerRegistered = true;
            }
        } catch (Throwable ignored) {}
    }

    public static void draw(Icon icon, double cx, double cy, double size, int argb) {
        drawRotated(icon, cx, cy, size, argb, 0.0f);
    }

    /** 双层着色绘制：基础层用 {@code baseArgb}，带信号点的强调层用 {@code accentArgb}。 */
    public static void drawDual(Icon icon, double cx, double cy, double size, int baseArgb, int accentArgb) {
        drawDualRotated(icon, cx, cy, size, baseArgb, accentArgb, 0.0f);
    }

    public static void drawDualRotated(Icon icon, double cx, double cy, double size,
                                       int baseArgb, int accentArgb, float degrees) {
        if (icon == null || size <= 1.0 || LiquidGlassRenderer.currentAlpha() <= 0.004f) return;
        if (!hasAccentLayer(icon) || baseArgb == accentArgb) {
            drawRotated(icon, cx, cy, size, baseArgb, degrees);
            return;
        }
        if (RtsTheme.isStoneborn()) {
            ForgeIcons.draw(icon, cx, cy, size, baseArgb, degrees);
            return;
        }
        if (CozyIcons.draw(CozyIcons.sprite(icon), cx, cy, size, baseArgb, degrees)) return;
        ensureReloadListener();
        int baseTex = getBaseTexture(icon);
        if (baseTex > 0) drawSprite(baseTex, cx, cy, size, baseArgb, degrees);
        int accentTex = getAccentTexture(icon);
        if (accentTex > 0) drawSprite(accentTex, cx, cy, size, accentArgb, degrees);
    }

    /** 围绕中心顺时针旋转 {@code degrees} 度。 */
    public static void drawRotated(Icon icon, double cx, double cy, double size, int argb, float degrees) {
        if (icon == null || size <= 1.0 || LiquidGlassRenderer.currentAlpha() <= 0.004f) return;
        if (RtsTheme.isStoneborn()) {
            ForgeIcons.draw(icon, cx, cy, size, argb, degrees);
            return;
        }
        if (CozyIcons.draw(CozyIcons.sprite(icon), cx, cy, size, argb, degrees)) return;
        ensureReloadListener();
        int texId = getMergedTexture(icon);
        if (texId > 0) drawSprite(texId, cx, cy, size, argb, degrees);
    }

    private static void drawSprite(int texId, double cx, double cy, double size, int argb, float degrees) {
        drawSprite(texId, cx, cy, size * 1.12, size * 1.12, argb, degrees, 0, 0, 1, 1);
    }

    static void drawSprite(int texId, double cx, double cy, double width, double height, int argb, float degrees,
                           double u0, double v0, double u1, double v1) {
        int col = LiquidGlassRenderer.modulateAlpha(argb);
        int alpha = (col >>> 24) & 0xFF;
        if (alpha <= 1) return;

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

        double halfWidth = width * 0.5, halfHeight = height * 0.5;
        double cos = 1.0;
        double sin = 0.0;
        if (Math.abs(degrees) > 0.25f) {
            double rad = Math.toRadians(degrees);
            cos = Math.cos(rad);
            sin = Math.sin(rad);
        }

        double dx0 = -halfWidth, dy0 = -halfHeight;
        double dx1 = halfWidth,  dy1 = -halfHeight;
        double dx2 = halfWidth,  dy2 = halfHeight;
        double dx3 = -halfWidth, dy3 = halfHeight;

        double x0 = cx + dx0 * cos - dy0 * sin, y0 = cy + dx0 * sin + dy0 * cos;
        double x1 = cx + dx1 * cos - dy1 * sin, y1 = cy + dx1 * sin + dy1 * cos;
        double x2 = cx + dx2 * cos - dy2 * sin, y2 = cy + dx2 * sin + dy2 * cos;
        double x3 = cx + dx3 * cos - dy3 * sin, y3 = cy + dx3 * sin + dy3 * cos;

        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.addVertexWithUV(x3, y3, 0.0, u0, v1);
        t.addVertexWithUV(x2, y2, 0.0, u1, v1);
        t.addVertexWithUV(x1, y1, 0.0, u1, v0);
        t.addVertexWithUV(x0, y0, 0.0, u0, v0);
        t.draw();

        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    /** 返回已就绪的图标种数。每个主题只预热其自身使用的纹理。 */
    public static int prewarmAllCpu() {
        if (RtsTheme.isStoneborn()) ForgeIcons.prepared();
        else CozyIcons.prewarm();
        return Icon.values().length;
    }

    static boolean hasPendingGpuUploads() {
        return ForgeIcons.hasPending() || CozyIcons.hasPending();
    }

    static int uploadPendingBudgeted(long deadlineNs) {
        ensureReloadListener();
        int uploaded = ForgeIcons.upload();
        if (uploaded > 0 && System.nanoTime() >= deadlineNs) return uploaded;
        return uploaded + CozyIcons.uploadPending(deadlineNs);
    }

    private static int getMergedTexture(Icon icon) {
        Integer existing = MERGED_TEXTURES.get(icon);
        if (existing != null) return existing;
        BufferedImage img = rasterizeIcon(icon);
        int texId = LiquidGlassRenderer.uploadWhiteAlphaTexture(img);
        MERGED_TEXTURES.put(icon, texId);
        return texId;
    }

    private static int getBaseTexture(Icon icon) {
        Integer existing = BASE_TEXTURES.get(icon);
        if (existing != null) return existing;
        BufferedImage img = rasterizeLayer(icon, true, false);
        int texId = LiquidGlassRenderer.uploadWhiteAlphaTexture(img);
        BASE_TEXTURES.put(icon, texId);
        return texId;
    }

    private static int getAccentTexture(Icon icon) {
        Integer existing = ACCENT_TEXTURES.get(icon);
        if (existing != null) return existing;
        BufferedImage img = loadPngOverride(icon.name().toLowerCase(Locale.ROOT) + "_accent");
        if (img == null) img = rasterizeLayer(icon, false, true);
        int texId = LiquidGlassRenderer.uploadWhiteAlphaTexture(img);
        ACCENT_TEXTURES.put(icon, texId);
        return texId;
    }

    /** 是否包含独立强调信号点（★）层。 */
    public static boolean hasAccentLayer(Icon icon) {
        return switch (icon) {
            case HOME, STORAGE, CRAFTING, WORKAREA, TOOLBOX,
                    SEARCH_GLOBAL, TASK, QUEUE_NEXT, SCAN_STORAGE,
                    TARGET, PATTERN, ISLAND, ISLAND_DOT, SERVER -> true;
            default -> false;
        };
    }

    /** 光栅化 64×64 纯白透明底合并图标（优先使用资源包/内置 PNG，缺图时回退 Java2D 矢量）。 */
    public static BufferedImage rasterizeIcon(Icon icon) {
        BufferedImage override = loadPngOverride(icon.name().toLowerCase(Locale.ROOT));
        if (override != null) return override;
        return rasterizeProcedural(icon);
    }

    /** 纯程序化光栅化（不读外部 PNG，供验证脚本、对照图与 PNG 导出工具使用）。 */
    public static BufferedImage rasterizeProcedural(Icon icon) {
        return rasterizeLayer(icon, true, true);
    }

    /** 按指定图层光栅化（用于单色合并、双层基础层、双层强调层及无头验收测试）。 */
    public static BufferedImage rasterizeLayer(Icon icon, boolean drawBase, boolean drawAccent) {
        BufferedImage img = new BufferedImage(SPRITE_PX, SPRITE_PX, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.scale(SPRITE_PX / 24.0, SPRITE_PX / 24.0);
        g.setColor(Color.WHITE);
        g.setStroke(MAIN_STROKE);
        if (drawBase) drawBaseGlyph(g, icon);
        if (drawAccent) drawAccentGlyph(g, icon);
        g.dispose();
        return img;
    }

    private static BufferedImage loadPngOverride(String fileName) {
        String rel = "textures/gui/commander/" + fileName + ".png";
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.getResourceManager() != null) {
                IResource res = mc.getResourceManager().getResource(new ResourceLocation("gtnhrts", rel));
                if (res != null) {
                    try (InputStream in = res.getInputStream()) {
                        if (in != null) {
                            BufferedImage img = ImageIO.read(in);
                            if (img != null) return img;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        try (InputStream in = RtsIcons.class.getResourceAsStream("/assets/gtnhrts/" + rel)) {
            if (in != null) return ImageIO.read(in);
        } catch (Throwable ignored) {}
        return null;
    }

    // =========================================================================
    //  24×24 网格几何绘制工具（全直线 + 45° 切角 + 平头端点）
    // =========================================================================

    private static void poly(Graphics2D g, boolean close, double... pts) {
        Path2D.Double p = new Path2D.Double();
        p.moveTo(pts[0], pts[1]);
        for (int i = 2; i < pts.length; i += 2) p.lineTo(pts[i], pts[i + 1]);
        if (close) p.closePath();
        g.draw(p);
    }

    private static void fillPoly(Graphics2D g, double... pts) {
        Path2D.Double p = new Path2D.Double();
        p.moveTo(pts[0], pts[1]);
        for (int i = 2; i < pts.length; i += 2) p.lineTo(pts[i], pts[i + 1]);
        p.closePath();
        g.fill(p);
    }

    private static void seg(Graphics2D g, double x1, double y1, double x2, double y2) {
        g.draw(new Line2D.Double(x1, y1, x2, y2));
    }

    private static void chamferRect(Graphics2D g, double x, double y, double w, double h,
                                    double tl, double tr, double br, double bl, boolean fill) {
        double[] pts = {
                x + tl, y,
                x + w - tr, y,
                x + w, y + tr,
                x + w, y + h - br,
                x + w - br, y + h,
                x + bl, y + h,
                x, y + h - bl,
                x, y + tl
        };
        if (fill) fillPoly(g, pts);
        else poly(g, true, pts);
    }

    private static void dot(Graphics2D g, double cx, double cy, double size) {
        g.fill(new Rectangle2D.Double(cx - size * 0.5, cy - size * 0.5, size, size));
    }

    /** 绘制等轴线框单元立方体（以 (cx, cy) 为中心，单位半宽 r）。 */
    private static void isoCube(Graphics2D g, double cx, double cy, double r) {
        double dx = r * 0.866;
        double dy = r * 0.5;
        poly(g, true,
                cx, cy - r,
                cx + dx, cy - dy,
                cx + dx, cy + dy,
                cx, cy + r,
                cx - dx, cy + dy,
                cx - dx, cy - dy);
        seg(g, cx, cy, cx, cy + r);
        seg(g, cx, cy, cx + dx, cy - dy);
        seg(g, cx, cy, cx - dx, cy - dy);
    }

    /** 绘制精简等轴 3 单位小立方体（供 13 种建造形状排列使用）。 */
    private static void unitCube(Graphics2D g, double cx, double cy, double r) {
        double dx = r * 0.866;
        double dy = r * 0.5;
        poly(g, true,
                cx, cy - r,
                cx + dx, cy - dy,
                cx + dx, cy + dy,
                cx, cy + r,
                cx - dx, cy + dy,
                cx - dx, cy - dy);
    }

    // =========================================================================
    //  强调层（★ 3×3 信号点 / 强调部件）
    // =========================================================================

    private static void drawAccentGlyph(Graphics2D g, Icon icon) {
        switch (icon) {
            case HOME -> dot(g, 12, 16, 3.0);
            case STORAGE -> dot(g, 12, 10.5, 3.0);
            case CRAFTING -> fillPoly(g, 20.5, 19.0, 16.5, 16.5, 16.5, 21.5);
            case WORKAREA -> fillPoly(g, 12, 8.2, 15.0, 10.0, 12, 11.8, 9.0, 10.0);
            case TOOLBOX -> dot(g, 12, 13.5, 3.0);
            case SEARCH_GLOBAL -> dot(g, 10.5, 10.5, 3.0);
            case TASK -> dot(g, 19.5, 16.5, 3.0);
            case QUEUE_NEXT -> fillPoly(g, 18.5, 12.0, 13.5, 9.0, 13.5, 15.0);
            case SCAN_STORAGE -> dot(g, 17.5, 6.5, 3.0);
            case TARGET -> dot(g, 12, 12, 3.2);
            case PATTERN -> dot(g, 17.5, 6.5, 2.8);
            case ISLAND, ISLAND_DOT -> dot(g, 16.5, 12.0, 3.0);
            case SERVER -> {
                dot(g, 16.8, 7.5, 2.4);
                dot(g, 16.8, 16.5, 2.4);
            }
            default -> {}
        }
    }

    // =========================================================================
    //  基础层（全量 24×24 线性工业符号）
    // =========================================================================

    private static void drawBaseGlyph(Graphics2D g, Icon icon) {
        switch (icon) {
            // ---------------- 导航（5） ----------------
            case HOME -> {
                // 仪表盘：180° 多段切角弧（两端切平）+ 右上指针 + 底部基线刻度
                poly(g, false, 3, 16, 3, 10.5, 7.5, 6, 16.5, 6, 21, 10.5, 21, 16);
                seg(g, 12, 16, 17.5, 10.5);
                seg(g, 3, 18.5, 6.5, 18.5);
                seg(g, 17.5, 18.5, 21, 18.5);
            }
            case STORAGE -> {
                // 正面储物箱：下两角 45° 斜切，上盖一道缝
                chamferRect(g, 3, 4.5, 18, 15, 0, 0, 3, 3, false);
                seg(g, 3, 10.5, 9.5, 10.5);
                seg(g, 14.5, 10.5, 21, 10.5);
            }
            case CRAFTING -> {
                // 3×3 空心合成格，右下格换箭头
                g.setStroke(THIN_STROKE);
                for (int r = 0; r < 3; r++) {
                    for (int c = 0; c < 3; c++) {
                        if (r == 2 && c == 2) continue;
                        double x = 3.2 + c * 6.0;
                        double y = 3.2 + r * 6.0;
                        g.draw(new Rectangle2D.Double(x, y, 4.2, 4.2));
                    }
                }
                g.setStroke(MAIN_STROKE);
                seg(g, 14.2, 19.0, 17.5, 19.0);
            }
            case WORKAREA -> {
                // 四个取景角围住一个等轴小方块
                poly(g, false, 3, 7.5, 3, 3, 7.5, 3);
                poly(g, false, 16.5, 3, 21, 3, 21, 7.5);
                poly(g, false, 21, 16.5, 21, 21, 16.5, 21);
                poly(g, false, 7.5, 21, 3, 21, 3, 16.5);
                g.setStroke(THIN_STROKE);
                isoCube(g, 12, 12, 4.5);
            }
            case TOOLBOX -> {
                // 工具箱：梯形提手 + 箱体下角切角 + 中部横缝
                poly(g, false, 8, 8, 9.5, 4.5, 14.5, 4.5, 16, 8);
                chamferRect(g, 3, 8, 18, 11.5, 0, 0, 2.5, 2.5, false);
                seg(g, 3, 13.5, 9.5, 13.5);
                seg(g, 14.5, 13.5, 21, 13.5);
            }

            // ---------------- 顶栏和外壳 ----------------
            case SEARCH -> {
                // 方形透镜（对角切）+ 45° 斜柄
                chamferRect(g, 3.5, 3.5, 12, 12, 3, 3, 3, 3, false);
                seg(g, 14.2, 14.2, 20.5, 20.5);
            }
            case SEARCH_GLOBAL -> {
                // 透镜里套经纬十字
                chamferRect(g, 3, 3, 14.5, 14.5, 3.5, 3.5, 3.5, 3.5, false);
                seg(g, 15.8, 15.8, 21, 21);
                g.setStroke(THIN_STROKE);
                seg(g, 3.8, 10.25, 16.7, 10.25);
                seg(g, 10.25, 3.8, 10.25, 16.7);
            }
            case SETTINGS -> {
                // 六齿梯形齿轮 + 中心方孔
                g.setStroke(THIN_STROKE);
                poly(g, true,
                        9.5, 3, 14.5, 3, 15.2, 5.8, 17.5, 6.8, 20.0, 5.5, 21.8, 9.5,
                        19.5, 11.2, 19.5, 12.8, 21.8, 14.5, 20.0, 18.5, 17.5, 17.2, 15.2, 18.2,
                        14.5, 21, 9.5, 21, 8.8, 18.2, 6.5, 17.2, 4.0, 18.5, 2.2, 14.5,
                        4.5, 12.8, 4.5, 11.2, 2.2, 9.5, 4.0, 5.5, 6.5, 6.8, 8.8, 5.8);
                g.setStroke(MAIN_STROKE);
                g.draw(new Rectangle2D.Double(9.5, 9.5, 5.0, 5.0));
            }
            case LOCK -> {
                chamferRect(g, 4.5, 10.5, 15, 10, 2, 0, 2, 0, false);
                poly(g, false, 8, 10.5, 8, 5.5, 10, 3.5, 14, 3.5, 16, 5.5, 16, 10.5);
                seg(g, 12, 14, 12, 17.5);
            }
            case UNLOCK -> {
                chamferRect(g, 4.5, 10.5, 15, 10, 2, 0, 2, 0, false);
                poly(g, false, 8, 10.5, 8, 5.5, 10, 3.5, 14.5, 3.5, 16.5, 5.5, 16.5, 7.2);
                seg(g, 12, 14, 12, 17.5);
            }
            case CLOSE -> {
                seg(g, 5.5, 5.5, 18.5, 18.5);
                seg(g, 18.5, 5.5, 5.5, 18.5);
            }
            case TASK -> {
                // 播放三角外套 270° 切角进度弧
                poly(g, false, 12, 3, 6.5, 3, 3, 6.5, 3, 17.5, 6.5, 21, 17.5, 21, 20.5, 18.0);
                fillPoly(g, 9.5, 8.2, 9.5, 15.8, 15.8, 12.5, 15.8, 11.5);
            }
            case SUN -> {
                chamferRect(g, 8.5, 8.5, 7, 7, 1.5, 1.5, 1.5, 1.5, false);
                seg(g, 12, 2.5, 12, 5.5);
                seg(g, 12, 18.5, 12, 21.5);
                seg(g, 2.5, 12, 5.5, 12);
                seg(g, 18.5, 12, 21.5, 12);
                seg(g, 5.2, 5.2, 7.3, 7.3);
                seg(g, 16.7, 16.7, 18.8, 18.8);
                seg(g, 18.8, 5.2, 16.7, 7.3);
                seg(g, 7.3, 16.7, 5.2, 18.8);
            }
            case MOON -> {
                // 弯月：外侧多段切角，内侧折线
                poly(g, true,
                        15.5, 3.5, 9.5, 4.2, 5.2, 8.5, 5.2, 15.5, 9.5, 19.8, 16.5, 19.8, 19.5, 16.5,
                        14.0, 16.2, 10.8, 13.0, 10.8, 9.2, 14.0, 6.2);
            }
            case DOCK -> {
                chamferRect(g, 2.5, 4.5, 19, 15, 2, 0, 2, 0, false);
                seg(g, 7.5, 4.5, 7.5, 19.5);
                seg(g, 16.5, 4.5, 16.5, 19.5);
                g.setStroke(THIN_STROKE);
                seg(g, 4.5, 9.5, 6.0, 9.5);
                seg(g, 4.5, 14.5, 6.0, 14.5);
                seg(g, 18.0, 9.5, 19.5, 9.5);
                seg(g, 18.0, 14.5, 19.5, 14.5);
            }
            case BACK -> {
                poly(g, false, 11, 5.5, 4.5, 12, 11, 18.5);
                seg(g, 5.5, 12, 20.5, 12);
            }
            case CHEVRON_LEFT -> poly(g, false, 15.5, 5.5, 9.0, 12, 15.5, 18.5);
            case CHEVRON_RIGHT -> poly(g, false, 8.5, 5.5, 15.0, 12, 8.5, 18.5);
            case CHEVRON_DOWN -> poly(g, false, 5.5, 8.5, 12, 15.0, 18.5, 8.5);
            case CHEVRON_UP -> poly(g, false, 5.5, 15.5, 12, 9.0, 18.5, 15.5);
            case MENU -> {
                seg(g, 3.5, 6.5, 20.5, 6.5);
                seg(g, 3.5, 12, 17.5, 12);
                seg(g, 3.5, 17.5, 20.5, 17.5);
            }

            // ---------------- 动作 ----------------
            case PLAY -> fillPoly(g, 6.5, 4.5, 6.5, 19.5, 19.0, 12.8, 19.0, 11.2);
            case PAUSE -> {
                fillPoly(g, 5.5, 6.5, 7.5, 4.5, 10.2, 4.5, 10.2, 19.5, 5.5, 19.5);
                fillPoly(g, 13.8, 6.5, 15.8, 4.5, 18.5, 4.5, 18.5, 19.5, 13.8, 19.5);
            }
            case STOP -> chamferRect(g, 5.5, 5.5, 13, 13, 2.5, 0, 2.5, 0, true);
            case RESUME -> {
                // 逆时针切角弧箭头 + 中间小三角（与 REFRESH / ROTATE 一眼区分）
                poly(g, false, 18.5, 9.5, 15.5, 5, 8.5, 5, 4.5, 9, 4.5, 15, 8.5, 19, 15.5, 19, 19.0, 15.5);
                poly(g, false, 19.5, 5.0, 18.5, 9.8, 13.8, 9.0);
                fillPoly(g, 10.0, 9.5, 10.0, 14.5, 14.2, 12.0);
            }
            case QUEUE_ADD -> {
                seg(g, 3.5, 6.0, 20.5, 6.0);
                seg(g, 3.5, 11.5, 20.5, 11.5);
                seg(g, 3.5, 17.0, 12.0, 17.0);
                seg(g, 14.5, 17.0, 21.0, 17.0);
                seg(g, 17.75, 13.75, 17.75, 20.25);
            }
            case QUEUE_NEXT -> {
                seg(g, 3.5, 6.0, 20.5, 6.0);
                seg(g, 3.5, 12.0, 11.5, 12.0);
                seg(g, 3.5, 18.0, 20.5, 18.0);
            }
            case CHECK -> poly(g, false, 4.0, 12.5, 9.5, 18.0, 20.0, 6.5);
            case PLUS -> {
                seg(g, 4.5, 12, 19.5, 12);
                seg(g, 12, 4.5, 12, 19.5);
            }
            case MINUS -> seg(g, 4.5, 12, 19.5, 12);
            case REFRESH -> {
                // 两段互追弧箭头 + 中心小方块
                poly(g, false, 5, 9.5, 8, 4.5, 16, 4.5, 19, 8.5);
                poly(g, false, 15, 8.5, 19.2, 8.5, 19.2, 4.3);
                poly(g, false, 19, 14.5, 16, 19.5, 8, 19.5, 5, 15.5);
                poly(g, false, 9, 15.5, 4.8, 15.5, 4.8, 19.7);
                dot(g, 12, 12, 2.8);
            }
            case SCAN_STORAGE -> {
                // 箱子轮廓 + 右上角叠小透镜
                poly(g, false, 11.5, 6.5, 3, 6.5, 3, 17.5, 5.5, 20, 16.5, 20, 19, 17.5, 19, 14);
                seg(g, 3, 12, 12.5, 12);
                chamferRect(g, 13.5, 2.5, 8, 8, 2, 2, 2, 2, false);
                seg(g, 19.8, 9.2, 22, 11.5);
            }
            case TARGET -> {
                // 方形准星：四段带缺口边框 + 四向刻度
                poly(g, false, 5, 9.5, 5, 5, 9.5, 5);
                poly(g, false, 14.5, 5, 19, 5, 19, 9.5);
                poly(g, false, 19, 14.5, 19, 19, 14.5, 19);
                poly(g, false, 9.5, 19, 5, 19, 5, 14.5);
                seg(g, 12, 2, 12, 5.5);
                seg(g, 12, 18.5, 12, 22);
                seg(g, 2, 12, 5.5, 12);
                seg(g, 18.5, 12, 22, 12);
            }
            case FILTER -> poly(g, true, 3.5, 4.5, 20.5, 4.5, 14, 12, 14, 18.5, 10, 20.5, 10, 12);
            case SORT -> {
                // 长中短三条横线 + 右侧下箭头
                seg(g, 3, 6, 13.5, 6);
                seg(g, 3, 12, 11.0, 12);
                seg(g, 3, 18, 8.5, 18);
                seg(g, 17.5, 5.5, 17.5, 18.5);
                poly(g, false, 14.0, 15.0, 17.5, 18.8, 21.0, 15.0);
            }
            case MORE -> {
                dot(g, 5.5, 12, 3.0);
                dot(g, 12.0, 12, 3.0);
                dot(g, 18.5, 12, 3.0);
            }
            case EDIT -> {
                poly(g, true, 4, 20, 5, 15, 16.5, 3.5, 20.5, 7.5, 9, 19);
                seg(g, 13.5, 6.5, 17.5, 10.5);
            }
            case SAVE -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 0, 4, 0, 0, false);
                poly(g, false, 8, 3.5, 8, 9, 14.5, 9, 14.5, 3.5);
                poly(g, false, 7, 20.5, 7, 14, 17, 14, 17, 20.5);
            }
            case COPY -> {
                chamferRect(g, 8.5, 8.5, 12, 12, 2, 0, 2, 0, false);
                poly(g, false, 6.5, 15.5, 3.5, 15.5, 3.5, 5.5, 5.5, 3.5, 15.5, 3.5, 15.5, 6.5);
            }
            case TRASH -> {
                seg(g, 3.5, 6.5, 20.5, 6.5);
                poly(g, false, 8.5, 6.5, 9.5, 3.5, 14.5, 3.5, 15.5, 6.5);
                poly(g, false, 5.5, 6.5, 7.2, 20.5, 16.8, 20.5, 18.5, 6.5);
                g.setStroke(THIN_STROKE);
                seg(g, 10.2, 10, 10.6, 17);
                seg(g, 13.8, 10, 13.4, 17);
            }
            case PIN -> {
                poly(g, true, 13.5, 3.5, 20.5, 10.5, 17.5, 11.5, 14, 15, 14, 18.5, 5.5, 10, 9, 10, 12.5, 6.5);
                seg(g, 9.5, 14.5, 3.5, 20.5);
            }
            case HEART -> {
                // 直线与 45° 线段拼成的像素工业心
                poly(g, true,
                        12, 20.0, 4.0, 12.0, 4.0, 7.5, 6.8, 4.8, 10.0, 4.8,
                        12, 7.0, 14.0, 4.8, 17.2, 4.8, 20.0, 7.5, 20.0, 12.0);
            }
            case PATTERN -> {
                // 右上切角卡片 + 小合成格
                chamferRect(g, 4, 3, 16, 18, 0, 4.5, 0, 0, false);
                g.setStroke(THIN_STROKE);
                g.draw(new Rectangle2D.Double(7.2, 9.5, 4.0, 4.0));
                g.draw(new Rectangle2D.Double(12.2, 9.5, 4.0, 4.0));
                g.draw(new Rectangle2D.Double(7.2, 14.5, 4.0, 4.0));
                g.draw(new Rectangle2D.Double(12.2, 14.5, 4.0, 4.0));
            }
            case BAN -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 3.5, 3.5, 3.5, 3.5, false);
                seg(g, 6.2, 6.2, 17.8, 17.8);
            }
            case DOWNLOAD -> {
                seg(g, 12, 3.5, 12, 15.0);
                poly(g, false, 7.2, 10.5, 12, 15.3, 16.8, 10.5);
                poly(g, false, 3.5, 15.5, 3.5, 18.5, 5.5, 20.5, 18.5, 20.5, 20.5, 18.5, 20.5, 15.5);
            }
            case SEND -> {
                poly(g, true, 3.5, 10.5, 20.5, 3.5, 14.0, 20.5, 11.0, 13.0);
                seg(g, 11.0, 13.0, 19.5, 4.5);
            }
            case FOLDER -> poly(g, true, 3, 5.5, 9.5, 5.5, 12, 8, 21, 8, 21, 17, 19, 19, 3, 19);
            case BOLT -> poly(g, false, 13.8, 3.0, 6.5, 12.2, 12.5, 12.2, 10.2, 21.0);

            // ---------------- 视图和信息 ----------------
            case TREE -> {
                g.draw(new Rectangle2D.Double(9.5, 3.5, 5, 4.5));
                seg(g, 12, 8.0, 12, 12.0);
                poly(g, false, 6, 15.8, 6, 12.0, 18, 12.0, 18, 15.8);
                g.draw(new Rectangle2D.Double(3.5, 16.0, 5, 4.5));
                g.draw(new Rectangle2D.Double(15.5, 16.0, 5, 4.5));
            }
            case LIST -> {
                for (double y : new double[] { 6.0, 12.0, 18.0 }) {
                    dot(g, 4.8, y, 2.4);
                    seg(g, 9.0, y, 20.5, y);
                }
            }
            case STEPS -> {
                seg(g, 7.5, 4.5, 7.5, 19.5);
                for (double y : new double[] { 5.5, 12.0, 18.5 }) {
                    dot(g, 7.5, y, 4.0);
                    seg(g, 12.0, y, 20.0, y);
                }
            }
            case MATERIALS -> {
                g.setStroke(THIN_STROKE);
                for (double y : new double[] { 4.2, 10.2, 16.2 }) {
                    g.draw(new Rectangle2D.Double(3.5, y, 4.2, 4.2));
                    seg(g, 10.5, y + 2.1, 20.5, y + 2.1);
                }
            }
            case FIT -> {
                poly(g, false, 3.5, 8.5, 3.5, 3.5, 8.5, 3.5);
                poly(g, false, 15.5, 3.5, 20.5, 3.5, 20.5, 8.5);
                poly(g, false, 20.5, 15.5, 20.5, 20.5, 15.5, 20.5);
                poly(g, false, 8.5, 20.5, 3.5, 20.5, 3.5, 15.5);
                dot(g, 12, 12, 3.0);
            }
            case EXPAND -> {
                poly(g, false, 3.5, 9, 3.5, 3.5, 9, 3.5);
                seg(g, 3.5, 3.5, 9.0, 9.0);
                poly(g, false, 15, 3.5, 20.5, 3.5, 20.5, 9);
                seg(g, 20.5, 3.5, 15.0, 9.0);
                poly(g, false, 20.5, 15, 20.5, 20.5, 15, 20.5);
                seg(g, 20.5, 20.5, 15.0, 15.0);
                poly(g, false, 9, 20.5, 3.5, 20.5, 3.5, 15);
                seg(g, 3.5, 20.5, 9.0, 15.0);
            }
            case COLLAPSE -> {
                poly(g, false, 9.5, 4.0, 9.5, 9.5, 4.0, 9.5);
                seg(g, 3.5, 3.5, 9.5, 9.5);
                poly(g, false, 14.5, 4.0, 14.5, 9.5, 20.0, 9.5);
                seg(g, 20.5, 3.5, 14.5, 9.5);
                poly(g, false, 14.5, 20.0, 14.5, 14.5, 20.0, 14.5);
                seg(g, 20.5, 20.5, 14.5, 14.5);
                poly(g, false, 9.5, 20.0, 9.5, 14.5, 4.0, 14.5);
                seg(g, 3.5, 20.5, 9.5, 14.5);
            }
            case CLOCK -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 4.8, 4.8, 4.8, 4.8, false);
                poly(g, false, 12, 7.0, 12, 12.2, 16.2, 14.2);
            }
            case WARNING -> {
                poly(g, true, 10.6, 4.0, 13.4, 4.0, 20.5, 19.5, 3.5, 19.5);
                seg(g, 12, 8.5, 12, 13.8);
                dot(g, 12, 16.5, 2.2);
            }
            case ERROR -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 4.8, 4.8, 4.8, 4.8, false);
                seg(g, 8.5, 8.5, 15.5, 15.5);
                seg(g, 15.5, 8.5, 8.5, 15.5);
            }
            case INFO -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 3, 0, 3, 0, false);
                dot(g, 12, 7.6, 2.2);
                seg(g, 12, 10.8, 12, 17.2);
            }
            case FLUID -> {
                // 折线收口水滴
                poly(g, true, 12, 3.2, 18.2, 11.8, 18.2, 16.0, 14.5, 20.2, 9.5, 20.2, 5.8, 16.0, 5.8, 11.8);
                g.setStroke(THIN_STROKE);
                seg(g, 9.0, 15.2, 11.2, 17.2);
            }
            case ITEM -> isoCube(g, 12, 12, 8.2);
            case EYE -> {
                poly(g, true, 2.5, 12, 8.0, 6.2, 16.0, 6.2, 21.5, 12, 16.0, 17.8, 8.0, 17.8);
                dot(g, 12, 12, 4.4);
            }

            // ---------------- 工作区和设备类型 ----------------
            case MACHINE -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 2, 0, 2, 0, false);
                chamferRect(g, 8.2, 8.2, 7.6, 7.6, 2.2, 2.2, 2.2, 2.2, false);
                dot(g, 6.2, 6.2, 1.6);
                dot(g, 17.8, 6.2, 1.6);
                dot(g, 17.8, 17.8, 1.6);
                dot(g, 6.2, 17.8, 1.6);
            }
            case MULTIBLOCK -> {
                g.setStroke(THIN_STROKE);
                g.draw(new Rectangle2D.Double(3.5, 3.5, 7.8, 7.8));
                g.draw(new Rectangle2D.Double(12.7, 3.5, 7.8, 7.8));
                g.draw(new Rectangle2D.Double(3.5, 12.7, 7.8, 7.8));
                g.draw(new Rectangle2D.Double(12.7, 12.7, 7.8, 7.8));
                dot(g, 7.4, 7.4, 3.0); // 左上控制器带窗
            }
            case STEAM -> {
                chamferRect(g, 4.0, 11.0, 16.0, 9.5, 2, 0, 2, 0, false);
                g.setStroke(THIN_STROKE);
                poly(g, false, 7.5, 9.2, 6.5, 6.5, 8.5, 3.5);
                poly(g, false, 12.0, 9.2, 11.0, 6.5, 13.0, 3.5);
                poly(g, false, 16.5, 9.2, 15.5, 6.5, 17.5, 3.5);
            }
            case FURNACE -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 2, 0, 2, 0, false);
                poly(g, true, 7.2, 18.0, 8.8, 11.0, 15.2, 11.0, 16.8, 18.0);
                fillPoly(g, 12.0, 12.5, 14.0, 16.8, 10.0, 16.8);
            }
            case CRAFT_TABLE -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 2, 2, 2, 2, false);
                g.setStroke(THIN_STROKE);
                seg(g, 9.2, 3.8, 9.2, 20.2);
                seg(g, 14.8, 3.8, 14.8, 20.2);
                seg(g, 3.8, 9.2, 20.2, 9.2);
                seg(g, 3.8, 14.8, 20.2, 14.8);
            }
            case TANK -> {
                chamferRect(g, 6.0, 3.0, 12.0, 18.0, 3, 3, 3, 3, false);
                g.setStroke(THIN_STROKE);
                seg(g, 13.5, 8.0, 17.5, 8.0);
                seg(g, 12.0, 12.0, 17.5, 12.0);
                seg(g, 13.5, 16.0, 17.5, 16.0);
            }
            case DRAWER -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 2, 0, 2, 0, false);
                seg(g, 12.0, 3.5, 12.0, 20.5);
                seg(g, 3.5, 12.0, 20.5, 12.0);
                g.setStroke(THIN_STROKE);
                seg(g, 6.2, 7.8, 9.3, 7.8);
                seg(g, 14.7, 7.8, 17.8, 7.8);
                seg(g, 6.2, 16.2, 9.3, 16.2);
                seg(g, 14.7, 16.2, 17.8, 16.2);
            }
            case BARREL -> {
                poly(g, true, 7.0, 3.5, 17.0, 3.5, 19.5, 8.0, 19.5, 16.0, 17.0, 20.5, 7.0, 20.5, 4.5, 16.0, 4.5, 8.0);
                seg(g, 4.8, 9.0, 19.2, 9.0);
                seg(g, 4.8, 15.0, 19.2, 15.0);
            }
            case ME_NETWORK -> {
                poly(g, true, 12, 3.0, 19.8, 7.5, 19.8, 16.5, 12, 21.0, 4.2, 16.5, 4.2, 7.5);
                dot(g, 12, 12, 3.4);
                g.setStroke(THIN_STROKE);
                seg(g, 12, 12, 12, 3.5);
                seg(g, 12, 12, 19.2, 16.2);
                seg(g, 12, 12, 4.8, 16.2);
            }
            case WORK_RANGE -> {
                poly(g, false, 3.5, 10.5, 3.5, 3.5, 10.5, 3.5);
                poly(g, false, 20.5, 13.5, 20.5, 20.5, 13.5, 20.5);
                g.setStroke(DASH_STROKE);
                seg(g, 6.5, 6.5, 17.5, 17.5);
            }
            case CLAIM -> {
                seg(g, 6.0, 3.5, 6.0, 20.5);
                poly(g, true, 6.0, 4.5, 19.5, 4.5, 16.5, 12.5, 6.0, 12.5);
            }
            case LINES -> {
                g.draw(new Rectangle2D.Double(3.0, 4.0, 4.8, 4.8));
                dot(g, 12.0, 12.0, 4.8);
                g.draw(new Rectangle2D.Double(16.2, 15.2, 4.8, 4.8));
                poly(g, false, 7.8, 6.4, 12.0, 6.4, 12.0, 9.6);
                poly(g, false, 12.0, 14.4, 12.0, 17.6, 16.2, 17.6);
            }
            case LINE_CONTINUOUS -> {
                poly(g, false, 4.5, 9.5, 4.5, 6.0, 7.0, 3.5, 17.0, 3.5, 19.5, 6.0, 19.5, 9.5);
                poly(g, false, 16.5, 7.5, 19.5, 10.0, 21.5, 7.0);
                poly(g, false, 19.5, 14.5, 19.5, 18.0, 17.0, 20.5, 7.0, 20.5, 4.5, 18.0, 4.5, 14.5);
                poly(g, false, 7.5, 16.5, 4.5, 14.0, 2.5, 17.0);
                g.draw(new Rectangle2D.Double(9.5, 9.5, 5.0, 5.0));
            }
            case LINE_AREA -> {
                g.setStroke(DASH_STROKE);
                g.draw(new Rectangle2D.Double(3.5, 3.5, 17, 17));
                g.setStroke(MAIN_STROKE);
                chamferRect(g, 8.5, 8.5, 7.0, 7.0, 1.5, 0, 1.5, 0, true);
            }
            case WRENCH -> {
                // 45° 开口扳手（宽口 C 形颚，16px 仍清晰辨识）
                poly(g, false, 15.2, 3.2, 12.2, 6.2, 14.5, 9.5, 17.8, 11.8, 20.8, 8.8);
                poly(g, false, 15.2, 3.2, 12.2, 3.2, 9.8, 5.6, 9.8, 10.2, 13.8, 14.2, 18.4, 14.2, 20.8, 11.8, 20.8, 8.8);
                seg(g, 11.2, 12.8, 4.0, 20.0);
                seg(g, 3.2, 19.2, 4.8, 20.8);
            }

            // ---------------- 设置分组 ----------------
            case PALETTE -> {
                poly(g, true, 12, 3.5, 18.5, 5.5, 20.5, 11.5, 17.0, 15.0, 14.5, 15.0, 14.5, 18.5, 11.0, 20.5, 5.5, 18.0, 3.5, 11.5, 6.0, 5.5);
                dot(g, 8.2, 9.5, 2.2);
                dot(g, 13.5, 7.8, 2.2);
                dot(g, 16.2, 11.5, 2.2);
            }
            case ISLAND, ISLAND_DOT -> {
                chamferRect(g, 2.5, 7.5, 19, 9, 3, 3, 3, 3, false);
                seg(g, 6.5, 12.0, 12.0, 12.0);
            }
            case ROUTE -> {
                dot(g, 5.5, 18.5, 3.2);
                g.draw(new Rectangle2D.Double(10.2, 9.8, 3.6, 3.6));
                dot(g, 18.5, 5.5, 3.6);
                poly(g, false, 7.0, 17.0, 12.0, 17.0, 12.0, 13.4);
                poly(g, false, 12.0, 9.8, 12.0, 5.5, 16.5, 5.5);
            }
            case CUBE_3D -> isoCube(g, 12, 12, 8.2);
            case SPEAKER -> {
                poly(g, true, 3.5, 9.0, 8.0, 9.0, 13.5, 4.5, 13.5, 19.5, 8.0, 15.0, 3.5, 15.0);
                g.setStroke(THIN_STROKE);
                poly(g, false, 16.2, 9.0, 18.0, 11.0, 18.0, 13.0, 16.2, 15.0);
                poly(g, false, 18.8, 6.5, 21.2, 9.5, 21.2, 14.5, 18.8, 17.5);
            }
            case KEYBOARD -> {
                chamferRect(g, 3.5, 4.0, 17, 16, 2.5, 2.5, 2.5, 2.5, false);
                g.setStroke(THIN_STROKE);
                chamferRect(g, 6.5, 6.5, 11, 10, 1.5, 1.5, 1.5, 1.5, false);
            }
            case AI_SPARK -> {
                fillPoly(g, 12, 3.0, 14.4, 9.6, 21.0, 12, 14.4, 14.4, 12, 21.0, 9.6, 14.4, 3.0, 12, 9.6, 9.6);
                dot(g, 18.8, 5.2, 2.0);
            }
            case SERVER -> {
                chamferRect(g, 3.5, 3.5, 17, 7.5, 2, 0, 2, 0, false);
                chamferRect(g, 3.5, 13.0, 17, 7.5, 2, 0, 2, 0, false);
                seg(g, 6.5, 7.25, 12.0, 7.25);
                seg(g, 6.5, 16.75, 12.0, 16.75);
            }

            // ---------------- 任务浮窗 ----------------
            case FPS -> {
                chamferRect(g, 3.0, 4.5, 18, 15, 2.5, 0, 2.5, 0, false);
                g.setStroke(THIN_STROKE);
                poly(g, false, 5.0, 14.5, 8.2, 14.5, 10.2, 8.5, 13.0, 16.0, 15.5, 11.0, 19.0, 11.0);
            }
            case PING -> {
                g.fill(new Rectangle2D.Double(4.0, 14.5, 3.5, 6.0));
                g.fill(new Rectangle2D.Double(10.25, 9.5, 3.5, 11.0));
                g.fill(new Rectangle2D.Double(16.5, 4.5, 3.5, 16.0));
            }
            case MUSIC -> {
                poly(g, false, 8.5, 16.5, 8.5, 5.5, 18.5, 3.8, 18.5, 14.5);
                dot(g, 6.8, 17.5, 4.0);
                dot(g, 16.8, 15.5, 4.0);
            }

            // ---------------- 旧版工具线性图标（按 45° 规则重画） ----------------
            case SPECIAL_LEAF -> {
                poly(g, true, 12, 3.5, 18.5, 9.5, 16.8, 16.5, 12, 19.0, 7.2, 16.5, 5.5, 9.5);
                seg(g, 12, 8.0, 12, 21.0);
            }
            case ORESIM -> {
                chamferRect(g, 4, 4, 16, 16, 4.5, 4.5, 4.5, 4.5, false);
                poly(g, true, 12, 8.2, 15.8, 12, 12, 15.8, 8.2, 12);
                seg(g, 12, 2, 12, 5.2);
                seg(g, 12, 18.8, 12, 22);
                seg(g, 2, 12, 5.2, 12);
                seg(g, 18.8, 12, 22, 12);
            }
            case TINKERS -> {
                seg(g, 4.5, 19.5, 13.5, 10.5);
                fillPoly(g, 9.5, 6.5, 13.5, 3.5, 20.5, 10.5, 17.5, 14.5);
            }
            case WORLD -> {
                chamferRect(g, 3.5, 3.5, 17, 17, 4.5, 4.5, 4.5, 4.5, false);
                fillPoly(g, 16.5, 7.5, 13.2, 13.2, 7.5, 16.5, 10.8, 10.8);
            }

            // ---------------- 俯视建造：模式 / 工具 / 顶栏 ----------------
            case MODE_INTERACT -> {
                // 手指点击方块
                g.draw(new Rectangle2D.Double(4.0, 13.5, 8.5, 7.0));
                poly(g, false, 11.5, 12.0, 11.5, 5.5, 14.5, 5.5, 14.5, 10.5, 19.5, 10.5, 19.5, 16.5, 15.5, 18.5);
                seg(g, 6.5, 7.0, 9.0, 9.5);
            }
            case MODE_LINK -> {
                // 链节连着箱子
                chamferRect(g, 3.0, 4.5, 9.0, 6.0, 2, 2, 2, 2, false);
                seg(g, 9.5, 7.5, 14.5, 12.5);
                chamferRect(g, 11.5, 11.5, 9.5, 8.5, 0, 0, 2, 2, false);
                seg(g, 11.5, 15.0, 21.0, 15.0);
            }
            case ROTATE -> {
                // 弧箭头绕一个方块（与 REFRESH / RESUME 明显区分）
                poly(g, false, 18.5, 7.5, 15.5, 4.0, 8.5, 4.0, 4.0, 8.5, 4.0, 15.5, 8.5, 20.0, 15.5, 20.0, 19.5, 16.0);
                poly(g, false, 15.0, 7.5, 19.2, 7.5, 19.2, 3.3);
                g.draw(new Rectangle2D.Double(9.5, 9.5, 5.0, 5.0));
            }
            case MODE_FUNNEL -> {
                poly(g, true, 4.5, 3.5, 19.5, 3.5, 14.0, 10.5, 10.0, 10.5);
                g.draw(new Rectangle2D.Double(8.0, 14.0, 8.0, 6.5));
                seg(g, 12.0, 10.5, 12.0, 13.8);
            }
            case PROJECTION -> {
                g.setStroke(DASH_STROKE);
                isoCube(g, 12, 12, 8.2);
            }
            case BLUEPRINTS -> {
                // 一卷半展开图纸，右边卷起，中间小线框方块
                poly(g, false, 16.0, 5.5, 4.5, 5.5, 3.0, 7.0, 3.0, 18.5, 16.0, 18.5);
                chamferRect(g, 16.0, 4.0, 4.5, 16.0, 1.5, 1.5, 1.5, 1.5, false);
                g.setStroke(THIN_STROKE);
                isoCube(g, 9.5, 12.0, 3.6);
            }
            case CULL -> {
                // 方块被斜线切掉一半
                poly(g, false, 4.5, 15.5, 4.5, 4.5, 15.5, 4.5);
                seg(g, 3.5, 20.5, 20.5, 3.5);
                g.setStroke(DASH_STROKE);
                poly(g, false, 8.5, 19.5, 19.5, 19.5, 19.5, 8.5);
            }
            case DEMOLISH -> {
                // 方块裂成两半
                poly(g, true, 3.5, 5.0, 10.5, 5.0, 9.2, 10.5, 11.2, 14.0, 9.5, 19.5, 3.5, 19.5);
                poly(g, true, 13.5, 4.5, 20.5, 4.5, 20.5, 19.0, 13.5, 19.0, 15.0, 13.8, 12.8, 10.2);
            }
            case REGION -> {
                poly(g, true, 12, 5.0, 20.0, 12.0, 12, 19.0, 4.0, 12.0);
                dot(g, 12, 5.0, 3.0);
                dot(g, 20.0, 12.0, 3.0);
                dot(g, 12, 19.0, 3.0);
                dot(g, 4.0, 12.0, 3.0);
            }
            case NAVIGATE -> fillPoly(g, 19.5, 4.5, 12.5, 20.0, 10.5, 13.5, 4.0, 11.5);
            case CHUNK_VIEW -> {
                g.draw(new Rectangle2D.Double(4.0, 4.0, 16.0, 16.0));
                seg(g, 12.0, 4.0, 12.0, 20.0);
                seg(g, 4.0, 12.0, 20.0, 12.0);
                seg(g, 2.0, 4.0, 4.0, 4.0);
                seg(g, 20.0, 20.0, 22.0, 20.0);
            }
            case DEVELOPER -> {
                poly(g, false, 8.0, 6.5, 3.0, 12.0, 8.0, 17.5);
                poly(g, false, 16.0, 6.5, 21.0, 12.0, 16.0, 17.5);
                seg(g, 13.8, 5.5, 10.2, 18.5);
            }
            case FILTER_BLOCK -> {
                poly(g, true, 3.5, 3.5, 16.5, 3.5, 11.5, 10.0, 8.5, 10.0);
                g.draw(new Rectangle2D.Double(13.0, 13.0, 7.5, 7.5));
                seg(g, 10.0, 10.0, 10.0, 17.0);
            }
            case GUIDE -> {
                poly(g, true, 3.0, 5.5, 11.5, 7.0, 11.5, 19.0, 3.0, 17.5);
                poly(g, true, 21.0, 5.5, 12.5, 7.0, 12.5, 19.0, 21.0, 17.5);
            }
            case OPERATING_MODE -> {
                chamferRect(g, 3.5, 14.5, 17.0, 6.0, 2, 2, 0, 0, false);
                seg(g, 12.0, 14.5, 17.5, 5.5);
                dot(g, 18.0, 5.0, 3.2);
            }
            case QUEST_DETECT -> {
                chamferRect(g, 4.0, 3.5, 14.5, 17.0, 0, 2.5, 0, 0, false);
                seg(g, 7.5, 3.5, 7.5, 20.5);
                seg(g, 13.0, 7.5, 13.0, 13.2);
                dot(g, 13.0, 16.2, 2.2);
            }
            case QUICK_BUILD -> {
                g.setStroke(THIN_STROKE);
                isoCube(g, 9.0, 13.5, 5.5);
                g.setStroke(MAIN_STROKE);
                poly(g, false, 18.0, 3.0, 13.8, 9.2, 17.8, 9.2, 15.2, 14.5);
            }
            case ULTIMINE -> {
                // 镐头外套连锁弧
                seg(g, 5.0, 19.0, 14.5, 9.5);
                poly(g, false, 9.5, 5.5, 15.0, 6.5, 18.5, 12.0);
                g.setStroke(THIN_STROKE);
                poly(g, false, 16.0, 3.0, 20.5, 5.5, 21.0, 10.5);
                poly(g, false, 3.0, 13.5, 3.5, 8.5, 7.5, 4.5);
            }

            // ---------------- 俯视建造：13 种等轴单元线框形状 ----------------
            case SHAPE_SINGLE -> {
                g.setStroke(THIN_STROKE);
                isoCube(g, 12, 12, 6.5);
            }
            case SHAPE_LINE -> {
                g.setStroke(THIN_STROKE);
                for (int i = 0; i < 4; i++) {
                    unitCube(g, 5.5 + i * 4.3, 16.5 - i * 3.0, 2.5);
                }
            }
            case SHAPE_WALL -> {
                g.setStroke(THIN_STROKE);
                for (int c = 0; c < 4; c++) {
                    for (int r = 0; r < 3; r++) {
                        unitCube(g, 5.2 + c * 4.5, 6.2 + r * 4.2 + c * 1.1, 1.9);
                    }
                }
            }
            case SHAPE_SURFACE -> {
                g.setStroke(THIN_STROKE);
                for (int gx = 0; gx < 3; gx++) {
                    for (int gz = 0; gz < 3; gz++) {
                        double cx = 12.0 + (gx - gz) * 3.6;
                        double cy = 7.5 + (gx + gz) * 2.1;
                        unitCube(g, cx, cy, 2.0);
                    }
                }
            }
            case SHAPE_BOX -> {
                g.setStroke(THIN_STROKE);
                isoCube(g, 12, 12, 8.5);
                // 边上单位刻度表达体块结构
                seg(g, 12, 7.8, 15.7, 9.9);
                seg(g, 12, 7.8, 8.3, 9.9);
                seg(g, 8.3, 14.1, 12, 16.2);
                seg(g, 15.7, 14.1, 12, 16.2);
            }
            case SHAPE_ROUND -> {
                g.setStroke(THIN_STROKE);
                for (int i = 0; i < 8; i++) {
                    double ang = i * Math.PI / 4.0;
                    unitCube(g, 12.0 + Math.cos(ang) * 7.2, 12.0 + Math.sin(ang) * 4.6, 1.9);
                }
            }
            case SHAPE_CYLINDER -> {
                g.setStroke(THIN_STROKE);
                poly(g, true, 7.5, 5.0, 16.5, 5.0, 19.5, 7.5, 16.5, 10.0, 7.5, 10.0, 4.5, 7.5);
                poly(g, true, 7.5, 14.0, 16.5, 14.0, 19.5, 16.5, 16.5, 19.0, 7.5, 19.0, 4.5, 16.5);
                seg(g, 4.5, 7.5, 4.5, 16.5);
                seg(g, 19.5, 7.5, 19.5, 16.5);
                seg(g, 12.0, 10.0, 12.0, 19.0);
            }
            case SHAPE_BALL -> {
                g.setStroke(THIN_STROKE);
                chamferRect(g, 4.0, 4.0, 16.0, 16.0, 4.8, 4.8, 4.8, 4.8, false);
                poly(g, true, 4.2, 12.0, 8.2, 9.2, 15.8, 9.2, 19.8, 12.0, 15.8, 14.8, 8.2, 14.8);
                poly(g, true, 12.0, 4.2, 14.8, 8.2, 14.8, 15.8, 12.0, 19.8, 9.2, 15.8, 9.2, 8.2);
            }
            case SHAPE_CHAIN -> {
                g.setStroke(THIN_STROKE);
                unitCube(g, 6.0, 17.0, 2.4);
                unitCube(g, 10.2, 12.5, 2.4);
                unitCube(g, 14.0, 14.5, 2.4);
                unitCube(g, 18.0, 7.5, 2.4);
                seg(g, 11.8, 10.6, 16.2, 8.8);
            }
            case SHAPE_STAIR -> {
                g.setStroke(THIN_STROKE);
                unitCube(g, 6.2, 17.2, 2.4);
                unitCube(g, 10.2, 14.2, 2.4);
                unitCube(g, 10.2, 17.8, 2.4);
                unitCube(g, 14.2, 11.2, 2.4);
                unitCube(g, 14.2, 14.8, 2.4);
                unitCube(g, 18.2, 8.2, 2.4);
            }
            case SHAPE_TREE_FELL -> {
                g.setStroke(THIN_STROKE);
                unitCube(g, 12.0, 17.5, 2.3);
                unitCube(g, 12.0, 13.0, 2.3);
                unitCube(g, 12.0, 7.2, 3.6);
                g.setStroke(MAIN_STROKE);
                seg(g, 5.5, 19.5, 18.5, 15.0);
            }
            case SHAPE_FILL_LAKE -> {
                g.setStroke(THIN_STROKE);
                poly(g, true, 3.5, 11.5, 8.5, 6.5, 16.5, 6.5, 20.5, 12.0, 16.0, 17.5, 7.5, 17.5);
                poly(g, false, 6.5, 11.0, 9.5, 9.8, 12.5, 11.0, 15.5, 9.8, 17.5, 11.0);
                poly(g, false, 7.5, 14.5, 10.5, 13.3, 13.5, 14.5, 16.5, 13.3);
            }
            case SHAPE_FILL_CAVE -> {
                g.setStroke(THIN_STROKE);
                poly(g, false, 3.5, 19.0, 3.5, 10.0, 8.5, 4.5, 15.5, 4.5, 20.5, 10.0, 20.5, 19.0);
                unitCube(g, 9.5, 15.8, 2.3);
                unitCube(g, 14.5, 15.8, 2.3);
                unitCube(g, 12.0, 11.5, 2.3);
            }
        }
    }
}
