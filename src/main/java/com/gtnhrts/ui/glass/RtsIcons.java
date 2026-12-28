package com.gtnhrts.ui.glass;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.resources.IReloadableResourceManager;
import org.lwjgl.opengl.GL11;

/** 所有风格共用一套线稿，绘制时根据主题和控件状态着色。 */
public final class RtsIcons {

    public enum Icon {
        // 既有核心图标（保留原枚举名）
        HOME, AI_SPARK, CRAFTING, BLUEPRINTS, STORAGE, LINES,
        SPECIAL_LEAF, ORESIM, TINKERS, WORLD,
        PLAY, PAUSE, CLOCK, WARNING, FLUID, STOP, RESUME, BOLT, SEARCH,
        MENU, CHEVRON_LEFT, CHEVRON_RIGHT, CHEVRON_DOWN, SETTINGS, PALETTE, CUBE_3D,
        ISLAND_DOT, CLOSE, CHECK, PLUS, MINUS, MUSIC, SUN, MOON,
        TARGET, TRASH, EDIT, REFRESH, SAVE, FOLDER, FILTER, FIT, MORE, LOCK, UNLOCK,
        TREE, LIST, SEND, COPY, DOCK, ROTATE, BAN, COLLAPSE, EXPAND, PIN, DOWNLOAD, HEART, STAR,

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

    private static boolean reloadListenerRegistered;

    private RtsIcons() {}

    public static void clearCache() {
        LineIcons.clear();
        ForgeIcons.clear();
    }

    static void ensureReloadListener() {
        if (reloadListenerRegistered) return;
        var mc = Minecraft.getMinecraft();
        if (mc != null && mc.getResourceManager() instanceof IReloadableResourceManager manager) {
            // 注册时会立即收到一次回调，不能丢弃刚在后台准备好的像素。
            manager.registerReloadListener(resources -> {
                if (reloadListenerRegistered) clearCache();
            });
            reloadListenerRegistered = true;
        }
    }

    public static void draw(Icon icon, double cx, double cy, double size, int argb) {
        drawRotated(icon, cx, cy, size, argb, 0);
    }

    /** 兼容原双层图标调用，线稿使用前景色。 */
    public static void drawDual(Icon icon, double cx, double cy, double size, int baseArgb, int accentArgb) {
        drawRotated(icon, cx, cy, size, baseArgb, 0);
    }

    public static void drawDualRotated(Icon icon, double cx, double cy, double size,
                                       int baseArgb, int accentArgb, float degrees) {
        drawRotated(icon, cx, cy, size, baseArgb, degrees);
    }

    public static void drawRotated(Icon icon, double cx, double cy, double size, int argb, float degrees) {
        if (icon == null || size <= 1.0 || LiquidGlassRenderer.currentAlpha() <= 0.004f) return;
        LineIcons.draw(icon, cx, cy, size, argb, degrees);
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

    public static int prewarmAllCpu() {
        LineIcons.prepared();
        return Icon.values().length;
    }

    static boolean hasPendingGpuUploads() {
        return LineIcons.pending();
    }

    static int uploadPendingBudgeted(long deadlineNs) {
        ensureReloadListener();
        return LineIcons.upload();
    }
}
