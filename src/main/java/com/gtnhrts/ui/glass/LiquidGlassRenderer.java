package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.core.geometry.UiRect;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 两套风格的贴图与可缩放的 HUD 几何图元，共用 OpenGL 和 Angelica Vulkan 的四边形提交路径。
 *
 * <p>面板保留原图边角，几何图元使用缓存的抗锯齿纹理。两者都由
 * {@link Tessellator#startDrawingQuads()} 批量绘制。</p>
 */
public final class LiquidGlassRenderer {

    private static final int PATCH_SCALE = 2;

    private static final class NinePatch {
        final int texId;
        final int logicalSize;
        final int corner;

        NinePatch(int texId, int logicalSize, int corner) {
            this.texId = texId;
            this.logicalSize = logicalSize;
            this.corner = corner;
        }
    }

    private static final Map<Integer, NinePatch> FILL_PATCHES = new HashMap<>();
    private static final Map<Integer, NinePatch> STROKE_PATCHES = new HashMap<>();
    private static final Map<Integer, NinePatch> SHADOW_PATCHES = new HashMap<>();
    // 用于环形图（Donut Ring）纹理的零分配 16 槽位原生类型 FNV-1a 64 位 LRU 缓存（零 StringBuilder / Long 装箱！）
    private static final int DONUT_CACHE_CAP = 16;
    private static final long[] DONUT_KEYS = new long[DONUT_CACHE_CAP];
    private static final int[] DONUT_TEX = new int[DONUT_CACHE_CAP];
    private static final long[] DONUT_STAMP = new long[DONUT_CACHE_CAP];
    private static int donutCount = 0;
    private static long donutClock = 0L;
    private static int circleRingTexId = 0;

    // 线程安全的纯 CPU 预光栅化贴图块缓存（由后台 UiPrewarmer 填充，在渲染线程按预算上传）
    private static final ConcurrentHashMap<Integer, BufferedImage> FILL_CPU = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, BufferedImage> STROKE_CPU = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, BufferedImage> SHADOW_CPU = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ResourceLocation, CozyTextures.Pixels> SKIN_CPU = new ConcurrentHashMap<>();
    private static volatile BufferedImage circleRingCpuImg;

    // 仅限渲染线程复用的像素数组与直接缓冲区（消除 Minecraft TextureUtil 每次上传分配 16MB int[] 的开销！）
    private static int[] uploadPixelScratch;
    private static IntBuffer uploadDirectBuf;

    // 层级不透明度栈（用于 TRM 下拉框/气泡框、模态窗、舞台与窗口的平滑淡入淡出）
    private static final float[] ALPHA_STACK = new float[32];
    private static int alphaDepth = 0;
    private static float activeAlpha = 1.0f;

    // 嵌套物理像素裁剪栈（严格求交并钳制为 >= 0 以保证 Vulkan 安全）
    private static final int[][] CLIP_STACK = new int[32][4];
    private static int clipDepth = 0;

    private static int cachedDispW;
    private static int cachedDispH;
    private static int cachedGuiScaleSetting = -1;
    private static int cachedScaleFactor = 2;

    // 轻量级主题切换圆环脉冲动效状态
    private static float waveOriginX;
    private static float waveOriginY;
    private static int waveColor = ForgePalette.GOLD;
    private static long waveStartMs;

    private LiquidGlassRenderer() {}

    /** 在帧边界处安全重置每帧的不透明度栈与裁剪栈。 */
    public static void resetFrameState() {
        alphaDepth = 0;
        activeAlpha = 1.0f;
        if (clipDepth > 0) {
            clipDepth = 0;
            try {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
            } catch (Throwable ignored) {}
        }
    }

    // =========================================================================
    //  层级不透明度栈（供动画弹窗、模态框、舞台及形态过渡使用）
    // =========================================================================

    public static void pushAlpha(float multiplier) {
        float clamped = Math.max(0.0f, Math.min(1.0f, multiplier));
        if (alphaDepth < ALPHA_STACK.length) {
            ALPHA_STACK[alphaDepth] = activeAlpha;
        }
        alphaDepth++;
        activeAlpha *= clamped;
    }

    public static void popAlpha() {
        if (alphaDepth > 0) {
            alphaDepth--;
            if (alphaDepth < ALPHA_STACK.length) {
                activeAlpha = ALPHA_STACK[alphaDepth];
            }
        } else {
            activeAlpha = 1.0f;
        }
    }

    public static float currentAlpha() {
        return activeAlpha;
    }

    public static int modulateAlpha(int argb) {
        if (activeAlpha >= 0.999f) return argb;
        int a = (argb >>> 24) & 0xFF;
        int na = Math.max(0, Math.min(255, Math.round(a * activeAlpha)));
        return (na << 24) | (argb & 0x00FFFFFF);
    }

    // =========================================================================
    //  缩放与渲染后端辅助方法
    // =========================================================================

    public static int getScaleFactor(Minecraft mc) {
        if (mc == null) return 2;
        int w = mc.displayWidth;
        int h = mc.displayHeight;
        int gs = mc.gameSettings != null ? mc.gameSettings.guiScale : 0;
        if (w != cachedDispW || h != cachedDispH || gs != cachedGuiScaleSetting) {
            ScaledResolution sr = new ScaledResolution(mc, w, h);
            cachedDispW = w;
            cachedDispH = h;
            cachedGuiScaleSetting = gs;
            cachedScaleFactor = Math.max(1, sr.getScaleFactor());
        }
        return cachedScaleFactor;
    }

    private static double activeScale(Minecraft mc) {
        if (UiScaleFrame.isActive()) return UiScaleFrame.dpr();
        return getScaleFactor(mc);
    }

    /** 在纯原生 GL/Vulkan 模式下恒为 false（无需 Skija/SkSL 着色器）。 */
    public static boolean isShaderPathActive() {
        return false;
    }

    public static void triggerThemeWave(float virtualX, float virtualY, int accentColor) {
        waveOriginX = virtualX;
        waveOriginY = virtualY;
        waveColor = accentColor;
        waveStartMs = System.currentTimeMillis();
    }

    /** 在纯 TRM-UI 分层表面模式下为空操作（零帧缓冲回读）。 */
    public static void captureBackdropIfNeeded(Minecraft mc, boolean isHud) {
    }

    // =========================================================================
    //  TRM-UI 分层表面（在 OpenGL 与 Vulkan 下保持 100% 一致）
    // =========================================================================

    public static void drawGlassSurface(double x, double y, double w, double h, double radius,
                                        int tintRgb, float tintAlpha, boolean isRootShell, boolean isIslandSurface) {
        if (w <= 1.0 || h <= 1.0) return;
        double r = Math.max(0.0, Math.min(radius, Math.min(w, h) * 0.5));
        RtsTheme.ThemeDef theme = RtsTheme.active();
        RtsTheme.Palette pal = RtsTheme.resolvedPalette(theme);

        // 指挥台和 NEI 侧栏使用半透明色层，保留原有九宫格绘制路径。
        if (isRootShell && !theme.trueGlass) {
            float opacity = Math.max(0.8f, Math.min(1f, tintAlpha));
            int top = RtsTheme.blendColor(tintRgb, 0xFFFFFFFF, pal.dark ? 0.035f : 0.12f);
            int edge = RtsTheme.withAlpha(pal.dark ? 0xFFFFFFFF : pal.ink, pal.dark ? 0.18f : 0.13f);
            drawSdfPanel(x, y, w, h, r, RtsTheme.withAlpha(top, opacity),
                    RtsTheme.withAlpha(tintRgb, Math.min(1f, opacity + 0.035f)), edge,
                    1f, pal.dark ? 0.42f : 0.2f, 24f, 8f, 0f, -1f);
            return;
        }
        int fill;
        if (theme.trueGlass) {
            // 为旧版玻璃主题提供清爽的半透明分层面板，避免背景模糊带来的兼容性风险
            float alpha = isRootShell ? 0.90f : (isIslandSurface ? 0.88f : 0.86f);
            fill = RtsTheme.withAlpha(tintRgb, alpha);
        } else {
            fill = 0xFF000000 | (tintRgb & 0xFFFFFF);
        }
        int border = theme.trueGlass
                ? RtsTheme.withAlpha(pal.ink, pal.dark ? 0.22f : 0.14f)
                : pal.trmHairline();
        float shadowA = (isRootShell || isIslandSurface)
                ? (pal.dark ? 0.54f : 0.22f)
                : (pal.dark ? 0.32f : 0.14f);
        float shadowBlur = (isRootShell || isIslandSurface) ? 26.0f : 16.0f;
        float shadowOff = (isRootShell || isIslandSurface) ? 10.0f : 5.0f;
        drawSdfPanel(x, y, w, h, r, fill, fill, border, 1.0f, shadowA, shadowBlur, shadowOff, 0.0f, -1.0f);
    }

    public static void drawSheetGlassSurface(double x, double y, double w, double h, double radius, int tintRgb) {
        if (w <= 1.0 || h <= 1.0) return;
        double r = Math.max(0.0, Math.min(radius, Math.min(w, h) * 0.5));
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        int fill = 0xFF000000 | (pal.trmSurface() & 0xFFFFFF);
        drawSdfPanel(x, y, w, h, r, fill, fill, pal.trmHairline(), 1.0f,
                pal.dark ? 0.62f : 0.24f, 28.0f, 11.0f, 0.0f, -1.0f);
    }

    public static void drawMusicCardSurface(double x, double y, double w, double h, double radius,
                                            int accentRgb, int secondaryRgb) {
        if (w <= 1.0 || h <= 1.0) return;
        RtsTheme.Palette pal = RtsTheme.resolvedPalette();
        int surf = pal.trmSurface();
        drawSdfPanel(x, y, w, h, radius, surf, surf, pal.trmHairline(), 1.0f,
                pal.dark ? 0.58f : 0.22f, 24.0f, 10.0f, 0.0f, -1.0f);
    }

    // =========================================================================
    //  Hi-DPI 九宫格抗锯齿矢量图元（仅使用 Vulkan 安全的四边形）
    // =========================================================================

    public static void drawSdfPanel(double x, double y, double w, double h, double radius,
                                    int topArgb, int botArgb, int borderArgb, float borderWidth,
                                    float shadowAlpha, float shadowBlur, float shadowOffY,
                                    float topSheen, float hueRimPhase) {
        if (w <= 0.5 || h <= 0.5 || activeAlpha <= 0.004f) return;
        double r = Math.max(0.0, Math.min(radius, Math.min(w, h) * 0.5));

        // 1. 柔和的高斯投影（缓存九宫格）
        if (shadowAlpha > 0.004f && shadowBlur > 0.5f) {
            drawSoftShadow(x, y + shadowOffY * 0.45, w, h, r, shadowBlur, shadowAlpha * 0.66f);
        }

        // 2. 表面填充（纯色或平滑垂直渐变）
        int topM = modulateAlpha(topArgb);
        int botM = modulateAlpha(botArgb);
        boolean hasTop = ((topM >>> 24) & 0xFF) > 1;
        boolean hasBot = ((botM >>> 24) & 0xFF) > 1;
        if (hasTop || hasBot) {
            if (r <= 0.65) {
                drawSolidOrGradientQuad(x, y, w, h, topM, botM);
            } else {
                int rKey = quantizeRadius(r);
                NinePatch patch = getFillPatch(rKey);
                drawNinePatch(patch, x, y, w, h, r, topM, botM, true);
            }
        }

        // 3. 清晰的 2x Hi-DPI 抗锯齿细线描边（缓存 8 边九宫格）
        int borderM = modulateAlpha(borderArgb);
        if (borderWidth > 0.05f && ((borderM >>> 24) & 0xFF) > 1) {
            if (r <= 0.65) {
                drawSquareOutline(x, y, w, h, Math.max(0.5, borderWidth), borderM);
            } else {
                int rKey = quantizeRadius(r);
                int bwQ = Math.max(1, Math.min(6, Math.round(borderWidth * 2.0f)));
                NinePatch strokePatch = getStrokePatch(rKey, bwQ);
                double drawCorner = Math.min(Math.min(w, h) * 0.5, r + 1.0);
                drawNinePatch(strokePatch, x, y, w, h, drawCorner, borderM, borderM, false);
            }
        }
    }

    public static void renderThemeWave(int screenW, int screenH) {
        if (waveStartMs <= 0L) return;
        long elapsed = System.currentTimeMillis() - waveStartMs;
        if (elapsed >= 680L) {
            waveStartMs = 0L;
            return;
        }
        float p = elapsed / 680.0f;
        float maxR = (float) Math.hypot(screenW, screenH) * 0.72f;
        for (int ring = 0; ring < 3; ring++) {
            float rp = Math.max(0f, Math.min(1f, (p - ring * 0.09f) / 0.78f));
            if (rp <= 0f || rp >= 1f) continue;
            float rad = 18.0f + maxR * (float) (1.0 - Math.pow(1.0 - rp, 2.4));
            float alpha = (1.0f - rp) * (0.32f - ring * 0.07f);
            drawCircleOutline(waveOriginX, waveOriginY, rad, 2.0f - ring * 0.4f, RtsTheme.withAlpha(waveColor, alpha));
        }
    }

    public static void drawRoundedRect(double x, double y, double w, double h, double radius, int argb) {
        if (w <= 0.0 || h <= 0.0 || activeAlpha <= 0.004f) return;
        int col = modulateAlpha(argb);
        if (((col >>> 24) & 0xFF) <= 1) return;
        double r = Math.max(0.0, Math.min(radius, Math.min(w, h) * 0.5));
        if (r <= 0.65) {
            drawSolidOrGradientQuad(x, y, w, h, col, col);
            return;
        }
        int rKey = quantizeRadius(r);
        NinePatch patch = getFillPatch(rKey);
        drawNinePatch(patch, x, y, w, h, r, col, col, true);
    }

    // One small seamless grain mask for the whole panel. UVs are relative to the window.
    private static int grainTexture;
    private static final int GRAIN_SIZE = 64;

    static BufferedImage grainTile() {
        var mask = new BufferedImage(GRAIN_SIZE, GRAIN_SIZE, BufferedImage.TYPE_INT_ARGB);
        var random = new java.util.Random(0x47544E48L);
        for (int y = 0; y < GRAIN_SIZE; y++) {
            for (int x = 0; x < GRAIN_SIZE; x++) {
                int alpha = random.nextInt(160) + (((x + y) & 7) == 0 ? 92 : 0);
                mask.setRGB(x, y, (alpha << 24) | 0xFFFFFF);
            }
        }
        return mask;
    }

    public static void drawGrain(int x, int y, int w, int h, int ink) {
        drawGrain((double) x, y, w, h, ink);
    }

    public static void drawGrain(double x, double y, double w, double h, int ink) {
        if (w <= 0 || h <= 0 || activeAlpha <= .004f) return;
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        if (grainTexture == 0) {
            grainTexture = uploadWhiteAlphaTexture(grainTile());
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, grainTexture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        } else GL11.glBindTexture(GL11.GL_TEXTURE_2D, grainTexture);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        int color = modulateAlpha(ink);
        GL11.glColor4f((color >> 16 & 255) / 255f, (color >> 8 & 255) / 255f, (color & 255) / 255f, (color >>> 24) / 255f);
        double u = w / GRAIN_SIZE, v = h / GRAIN_SIZE;
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.addVertexWithUV(x, y + h, 0, 0, v);
        t.addVertexWithUV(x + w, y + h, 0, u, v);
        t.addVertexWithUV(x + w, y, 0, u, 0);
        t.addVertexWithUV(x, y, 0, 0, 0);
        t.draw();
        GL11.glColor4f(1f, 1f, 1f, 1f);
    }

    public static void drawRoundedGradientRect(double x, double y, double w, double h, double radius,
                                               int topArgb, int bottomArgb) {
        if (w <= 0.0 || h <= 0.0 || activeAlpha <= 0.004f) return;
        int tCol = modulateAlpha(topArgb);
        int bCol = modulateAlpha(bottomArgb);
        if (((tCol >>> 24) & 0xFF) <= 1 && ((bCol >>> 24) & 0xFF) <= 1) return;
        double r = Math.max(0.0, Math.min(radius, Math.min(w, h) * 0.5));
        if (r <= 0.65) {
            drawSolidOrGradientQuad(x, y, w, h, tCol, bCol);
            return;
        }
        int rKey = quantizeRadius(r);
        NinePatch patch = getFillPatch(rKey);
        drawNinePatch(patch, x, y, w, h, r, tCol, bCol, true);
    }

    public static void drawRoundedOutline(double x, double y, double w, double h, double radius,
                                          float lineWidth, int argb) {
        if (w <= 0.0 || h <= 0.0 || activeAlpha <= 0.004f) return;
        drawSdfPanel(x, y, w, h, radius, 0, 0, argb, lineWidth, 0f, 0f, 0f, 0f, -1f);
    }

    public static void drawCircle(double cx, double cy, double radius, int argb) {
        if (radius <= 0.2 || activeAlpha <= 0.004f) return;
        drawRoundedRect(cx - radius, cy - radius, radius * 2.0, radius * 2.0, radius, argb);
    }

    public static void drawCircleOutline(double cx, double cy, double radius, float lineWidth, int argb) {
        if (radius <= 0.5 || activeAlpha <= 0.004f) return;
        int col = modulateAlpha(argb);
        if (((col >>> 24) & 0xFF) <= 1) return;
        int tex = getCircleRingTex();
        float a = ((col >>> 24) & 0xFF) / 255.0f;
        float r = ((col >> 16) & 0xFF) / 255.0f;
        float g = ((col >> 8) & 0xFF) / 255.0f;
        float b = (col & 0xFF) / 255.0f;

        beginTexturedState(tex);
        GL11.glColor4f(r, g, b, a);
        double x0 = cx - radius;
        double y0 = cy - radius;
        double x1 = cx + radius;
        double y1 = cy + radius;
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.addVertexWithUV(x0, y1, 0.0, 0.0, 1.0);
        t.addVertexWithUV(x1, y1, 0.0, 1.0, 1.0);
        t.addVertexWithUV(x1, y0, 0.0, 1.0, 0.0);
        t.addVertexWithUV(x0, y0, 0.0, 0.0, 0.0);
        t.draw();
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    // =========================================================================
    //  GT 机房铭牌基础绘制原语（单 Tessellator GL_QUADS 批次，零每帧纹理分配）
    // =========================================================================

    public static final int CORNER_TL = 1;
    public static final int CORNER_TR = 2;
    public static final int CORNER_BR = 4;
    public static final int CORNER_BL = 8;
    public static final int CORNERS_DIAG = CORNER_TL | CORNER_BR;
    public static final int CORNERS_ALL = CORNER_TL | CORNER_TR | CORNER_BR | CORNER_BL;

    public enum LedState {
        RUNNING, READY, RESTRICTED, FAULT, UNKNOWN
    }

    private static void beginFlatQuadBatch() {
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
    }

    private static void endFlatQuadBatch() {
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    private static void setTessColor(Tessellator t, int argb) {
        t.setColorRGBA((argb >> 16) & 0xFF, (argb >> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF);
    }

    private static void emitRect(Tessellator t, double x, double y, double w, double h) {
        if (w <= 0.0 || h <= 0.0) return;
        t.addVertex(x, y + h, 0.0);
        t.addVertex(x + w, y + h, 0.0);
        t.addVertex(x + w, y, 0.0);
        t.addVertex(x, y, 0.0);
    }

    private static void emitQuad(Tessellator t, double x0, double y0, double x1, double y1,
                                 double x2, double y2, double x3, double y3) {
        t.addVertex(x0, y0, 0.0);
        t.addVertex(x1, y1, 0.0);
        t.addVertex(x2, y2, 0.0);
        t.addVertex(x3, y3, 0.0);
    }

    /** 保留旧调用签名。像素样式的描边与槽位都使用直角。 */
    public static void chamferFill(double x, double y, double w, double h, double cut, int corners, int argb) {
        drawRoundedRect(x, y, w, h, corners == 0 || RtsTheme.isStoneborn() ? 0 : cut, argb);
    }

    /** Compatibility entry for batched flat fills. Stack amounts use the text renderer directly. */
    public static void chamferBatch(UiRect[] boxes, double cut, int corners, int argb) {
        int color = modulateAlpha(argb);
        if (color >>> 24 <= 1) return;
        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        setTessColor(t, color);
        for (UiRect box : boxes) {
            if (box != null) emitRect(t, box.getX(), box.getY(), box.getWidth(), box.getHeight());
        }
        t.draw();
        endFlatQuadBatch();
    }

    public static void chamferFillGradient(double x, double y, double w, double h, double cut, int corners,
                                           int topArgb, int botArgb) {
        drawRoundedGradientRect(x, y, w, h, corners == 0 || RtsTheme.isStoneborn() ? 0 : cut, topArgb, botArgb);
    }

    public static void chamferFrame(double x, double y, double w, double h, double cut, int corners,
                                    int outer, int bevelHi, int bevelLo, boolean raised) {
        if (w < 3 || h < 3) return;
        if (RtsTheme.isStoneborn()) cut = 0;
        drawRoundedOutline(x, y, w, h, cut, 1, outer);
        drawRoundedOutline(x + 1, y + 1, w - 2, h - 2, Math.max(0, cut - 1), 1, raised ? bevelHi : bevelLo);
    }

    public static void chamferOutline(double x, double y, double w, double h, double cut, int corners,
                                      double thickness, int argb) {
        drawRoundedOutline(x, y, w, h, RtsTheme.isStoneborn() ? 0 : cut, (float) thickness, argb);
    }

    public static void cornerBrackets(double x, double y, double w, double h,
                                      double arm, double thickness, double cut, int argb) {
        cornerBrackets(x, y, w, h, arm, thickness, cut, CORNERS_DIAG, argb);
    }

    public static void cornerBrackets(double x, double y, double w, double h,
                                      double arm, double thickness, double cut, int corners, int argb) {
        if (RtsTheme.isStoneborn()) SkinSprite.SELECTOR.draw(x, y, w, h, argb);
        else CozyTextures.RING.draw(x, y, w, h, argb, thickness > 1 ? 1 : .72);
    }

    public static void hazardStrip(double x, double y, double w, double h, int hazardA, int hazardB, float alpha) {
        drawRoundedRect(x, y, w, h, RtsTheme.isStoneborn() ? 0 : Math.min(w, h) * .5, RtsTheme.withAlpha(hazardA, alpha));
    }

    /**
     * 信号灯（4×4 或 6×6）：形状直接区分状态，外加 1px {@code frameOuter} 暗环。
     * <ul>
     *   <li>RUNNING：青色圆（开启动画时 1.2s 周期 70%–100% 呼吸）</li>
     *   <li>READY：绿色圆（常亮）</li>
     *   <li>RESTRICTED：橙色方（常亮）</li>
     *   <li>FAULT：红色三角（常亮，不闪烁）</li>
     *   <li>UNKNOWN：灰色空心圆（常亮）</li>
     * </ul>
     */
    public static void led(double x, double y, double size, LedState state,
                           int outerArgb, int fillArgb, boolean animate) {
        if (size < 3.0 || activeAlpha <= 0.004f) return;
        int outCol = modulateAlpha(outerArgb);
        int effFill = fillArgb;
        if (state == LedState.RUNNING && animate) {
            double phase = (System.currentTimeMillis() % 1200L) / 1200.0;
            float breath = 0.70f + 0.30f * (float) (0.5 + 0.5 * Math.sin(phase * Math.PI * 2.0));
            effFill = RtsTheme.withAlpha(fillArgb, breath);
        }
        int fillCol = modulateAlpha(effFill);
        double cx = x + size * 0.5;
        double cy = y + size * 0.5;

        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();

        switch (state) {
            case RESTRICTED -> {
                setTessColor(t, outCol);
                emitRect(t, x - 1.0, y - 1.0, size + 2.0, size + 2.0);
                setTessColor(t, fillCol);
                emitRect(t, x, y, size, size);
            }
            case FAULT -> {
                // 向上尖角三角形 + 1px 外暗环（使用退化四边形绘制尖顶）
                double pad = 1.0;
                setTessColor(t, outCol);
                emitQuad(t, x - pad - 0.5, y + size + pad, x + size + pad + 0.5, y + size + pad,
                        cx + 0.4, y - pad - 0.4, cx - 0.4, y - pad - 0.4);
                setTessColor(t, fillCol);
                emitQuad(t, x - 0.3, y + size, x + size + 0.3, y + size,
                        cx + 0.2, y, cx - 0.2, y);
            }
            case UNKNOWN -> {
                // 空心圆（八边形暗环底 + 灰色外圈 + 中央暗芯）
                emitOctagon(t, cx, cy, size * 0.5 + 1.0, outCol);
                emitOctagon(t, cx, cy, size * 0.5, fillCol);
                double innerR = Math.max(0.8, size * 0.5 - Math.max(1.0, size * 0.26));
                emitOctagon(t, cx, cy, innerR, outCol);
            }
            case RUNNING, READY -> {
                emitOctagon(t, cx, cy, size * 0.5 + 1.0, outCol);
                emitOctagon(t, cx, cy, size * 0.5, fillCol);
            }
        }

        t.draw();
        endFlatQuadBatch();
    }

    private static void emitOctagon(Tessellator t, double cx, double cy, double r, int argb) {
        if (r <= 0.1 || ((argb >>> 24) & 0xFF) <= 1) return;
        double k = r * 0.41421356; // tan(22.5°)
        setTessColor(t, argb);
        // 上梯形 + 中矩形 + 下梯形 = 完整正八边形（圆灯）
        emitQuad(t, cx - r, cy - k, cx + r, cy - k, cx + k, cy - r, cx - k, cy - r);
        emitRect(t, cx - r, cy - k, r * 2.0, k * 2.0);
        emitQuad(t, cx - k, cy + r, cx + k, cy + r, cx + r, cy + k, cx - r, cy + k);
    }

    /** 旧版装饰入口。四角与装饰已包含在各自的图集内。 */
    public static void drawRivets(double x, double y, double w, double h, double cut, int argb) {}

    public static void drawBlueprintGrid(double x, double y, double w, double h, int dotArgb) {}

    public static void drawGrooveLine(double x, double y, double length, boolean horizontal,
                                      int darkArgb, int lightArgb) {
        drawRoundedRect(x, y, horizontal ? length : 1, horizontal ? 1 : length, 0, darkArgb);
    }

    public static void drawChamferBar(double x, double y, double w, double h, boolean horizontal, int argb) {
        drawRoundedRect(x, y, w, h, Math.min(w, h) * .5, argb);
    }

    /** 进度条 45° 扫光带（仅在动画开启且任务进行中时绘制）。 */
    public static void drawProgressSheen(double x, double y, double w, double h, int argb, float phase01) {
        if (w <= 4.0 || h <= 1.0 || activeAlpha <= 0.004f) return;
        int col = modulateAlpha(argb);
        if (((col >>> 24) & 0xFF) <= 1) return;
        double bandW = Math.min(18.0, Math.max(6.0, h * 3.0));
        double pos = -bandW - h + (w + bandW * 2.0 + h) * phase01;
        double top0 = Math.max(0.0, Math.min(w, pos));
        double top1 = Math.max(0.0, Math.min(w, pos + bandW));
        double bot0 = Math.max(0.0, Math.min(w, pos + h));
        double bot1 = Math.max(0.0, Math.min(w, pos + bandW + h));
        if (top1 <= top0 && bot1 <= bot0) return;

        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        setTessColor(t, col);
        emitQuad(t, x + bot0, y + h, x + bot1, y + h, x + top1, y, x + top0, y);
        t.draw();
        endFlatQuadBatch();
    }

    private static final long FNV64_INIT = 0xcbf29ce484222325L;
    private static final long FNV64_PRIME = 0x100000001b3L;

    private static long mixFnv64(long h, int val) {
        h = (h ^ (val & 0xFFL)) * FNV64_PRIME;
        h = (h ^ ((val >>> 8) & 0xFFL)) * FNV64_PRIME;
        h = (h ^ ((val >>> 16) & 0xFFL)) * FNV64_PRIME;
        h = (h ^ ((val >>> 24) & 0xFFL)) * FNV64_PRIME;
        return h;
    }

    /** 用于环形图（Donut Ring）分段的纯 Java 零分配 64 位 FNV-1a 缓存键计算。 */
    public static long computeDonutHash(int sz, int th, int trackArgb, int[] values, int[] colors) {
        int n = (values != null && colors != null) ? Math.min(values.length, colors.length) : 0;
        long h = FNV64_INIT;
        h = mixFnv64(h, sz);
        h = mixFnv64(h, th);
        h = mixFnv64(h, trackArgb);
        h = mixFnv64(h, n);
        for (int i = 0; i < n; i++) {
            int v = Math.max(0, values[i]);
            h = mixFnv64(h, v);
            h = mixFnv64(h, colors[i]);
        }
        return h;
    }

    /**
     * 使用 LRU 缓存的 ARGB 纹理并以单个 Vulkan 安全四边形绘制清晰的 2x Hi-DPI 抗锯齿多段
     * TRM-UI 环形图（与 Web 预览版的 {@code <Ring>} 组件完全对齐）。
     */
    public static void drawDonutRing(double x, double y, double size, double thickness,
                                     int trackArgb, int[] values, int[] colors) {
        if (size <= 8.0) return;
        int sz = Math.max(32, Math.min(256, (int) Math.round(size)));
        int th = Math.max(4, Math.min(sz / 3, (int) Math.round(thickness)));
        int n = (values != null && colors != null) ? Math.min(values.length, colors.length) : 0;

        long cacheKey = computeDonutHash(sz, th, trackArgb, values, colors);
        int texId = 0;
        for (int i = 0; i < donutCount; i++) {
            if (DONUT_KEYS[i] == cacheKey && DONUT_TEX[i] != 0) {
                DONUT_STAMP[i] = ++donutClock;
                texId = DONUT_TEX[i];
                break;
            }
        }
        if (texId == 0) {
            long total = 0L;
            for (int i = 0; i < n; i++) {
                total += Math.max(0, values[i]);
            }
            int px = sz * PATCH_SCALE;
            BufferedImage img = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.scale(PATCH_SCALE, PATCH_SCALE);

            double pad = th * 0.5 + 1.5;
            double dia = sz - pad * 2.0;

            // 底层圆形轨道背景
            g.setStroke(new BasicStroke((float) th, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
            g.setColor(new Color((trackArgb >> 16) & 0xFF, (trackArgb >> 8) & 0xFF, trackArgb & 0xFF, (trackArgb >>> 24) & 0xFF));
            g.draw(new Ellipse2D.Double(pad, pad, dia, dia));

            if (total > 0L) {
                int nonZero = 0;
                for (int i = 0; i < n; i++) {
                    if (values[i] > 0) nonZero++;
                }
                double gapDeg = nonZero > 1 ? 3.5 : 0.0;
                double cursorDeg = 90.0; // 从 12 点钟方向起笔，顺时针扫过（在 Java2D 中对应负角度跨度）
                g.setStroke(new BasicStroke((float) th, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
                for (int i = 0; i < n; i++) {
                    int v = Math.max(0, values[i]);
                    if (v <= 0) continue;
                    double rawSweep = 360.0 * v / (double) total;
                    double drawSweep = Math.max(2.0, rawSweep - gapDeg);
                    int col = colors[i];
                    g.setColor(new Color((col >> 16) & 0xFF, (col >> 8) & 0xFF, col & 0xFF, (col >>> 24) & 0xFF));
                    g.draw(new Arc2D.Double(pad, pad, dia, dia, cursorDeg - gapDeg * 0.5, -drawSweep, Arc2D.OPEN));
                    cursorDeg -= rawSweep;
                }
            }
            g.dispose();

            texId = uploadDirectArgbTexture(img);
            int slot;
            if (donutCount < DONUT_CACHE_CAP) {
                slot = donutCount++;
            } else {
                slot = 0;
                long oldest = DONUT_STAMP[0];
                for (int i = 1; i < DONUT_CACHE_CAP; i++) {
                    if (DONUT_STAMP[i] < oldest) {
                        oldest = DONUT_STAMP[i];
                        slot = i;
                    }
                }
                int oldTex = DONUT_TEX[slot];
                if (oldTex != 0) {
                    try { TextureUtil.deleteTexture(oldTex); } catch (Throwable ignored) {}
                }
            }
            DONUT_KEYS[slot] = cacheKey;
            DONUT_TEX[slot] = texId;
            DONUT_STAMP[slot] = ++donutClock;
        }

        beginTexturedState(texId);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, activeAlpha);
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.addVertexWithUV(x, y + size, 0.0, 0.0, 1.0);
        t.addVertexWithUV(x + size, y + size, 0.0, 1.0, 1.0);
        t.addVertexWithUV(x + size, y, 0.0, 1.0, 0.0);
        t.addVertexWithUV(x, y, 0.0, 0.0, 0.0);
        t.draw();
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    // =========================================================================
    //  嵌套式 Vulkan 安全物理像素 Scissor 裁剪栈
    // =========================================================================

    /**
     * 纯 Java 裁剪栈入栈（100% 支持无头测试；即便 {@code clipDepth > CLIP_STACK.length}
     * 也与 {@link #popClipRectPure()} 严格对称）。
     *
     * @return 当前生效的裁剪矩形 {@code [sx0, syBottom, sw, sh]}
     */
    public static int[] pushClipRectPure(int dispW, int dispH, double sf, double x, double y, double w, double h) {
        int safeW = Math.max(1, dispW);
        int safeH = Math.max(1, dispH);
        int sx0 = Math.max(0, Math.min(safeW, (int) Math.floor(x * sf)));
        int sx1 = Math.max(sx0, Math.min(safeW, (int) Math.ceil((x + Math.max(0.0, w)) * sf)));
        int syBottom = Math.max(0, Math.min(safeH, (int) Math.floor(safeH - (y + Math.max(0.0, h)) * sf)));
        int syTop = Math.max(syBottom, Math.min(safeH, (int) Math.ceil(safeH - y * sf)));

        if (clipDepth > 0) {
            int parentIdx = Math.min(clipDepth - 1, CLIP_STACK.length - 1);
            int[] parent = CLIP_STACK[parentIdx];
            int px0 = parent[0], py0 = parent[1], px1 = px0 + parent[2], py1 = py0 + parent[3];
            sx0 = Math.max(sx0, px0);
            sx1 = Math.max(sx0, Math.min(sx1, px1));
            syBottom = Math.max(syBottom, py0);
            syTop = Math.max(syBottom, Math.min(syTop, py1));
        }

        int sw = Math.max(0, sx1 - sx0);
        int sh = Math.max(0, syTop - syBottom);
        if (clipDepth < CLIP_STACK.length) {
            CLIP_STACK[clipDepth][0] = sx0;
            CLIP_STACK[clipDepth][1] = syBottom;
            CLIP_STACK[clipDepth][2] = sw;
            CLIP_STACK[clipDepth][3] = sh;
            clipDepth++;
            return CLIP_STACK[clipDepth - 1];
        }
        // 栈深度溢出时仍递增 clipDepth，确保每次 pushClip 都精确对应一次 popClip！
        clipDepth++;
        return CLIP_STACK[CLIP_STACK.length - 1];
    }

    /**
     * 纯 Java 裁剪栈出栈，返回恢复后的父级裁剪矩形；栈清空时返回 {@code null}。
     */
    public static int[] popClipRectPure() {
        if (clipDepth > 0) {
            clipDepth--;
        }
        if (clipDepth > 0) {
            return CLIP_STACK[Math.min(clipDepth - 1, CLIP_STACK.length - 1)];
        }
        return null;
    }

    public static int getClipDepth() {
        return clipDepth;
    }

    public static void pushClip(Minecraft mc, double x, double y, double w, double h) {
        if (mc == null) {
            pushClipRectPure(1280, 720, 1.0, x, y, w, h);
            return;
        }
        double sf = activeScale(mc);
        int[] rect = pushClipRectPure(mc.displayWidth, mc.displayHeight, sf, x, y, w, h);
        int sx0 = rect[0];
        int syBottom = rect[1];
        int sw = rect[2];
        int sh = rect[3];
        // Angelica 2.2 Vulkan SDLGPU 会对宽高为 0 的退化裁剪区输出警告日志；
        // 将退化裁剪区钳制为角落外的 1x1 像素 (0,0,1,1)，既避免日志刷屏又能裁掉所有片元！
        GL11.glEnable(GL11.GL_SCISSOR_TEST);
        if (sw <= 0 || sh <= 0) {
            GL11.glScissor(0, 0, 1, 1);
        } else {
            GL11.glScissor(sx0, syBottom, sw, sh);
        }
    }

    public static void popClip() {
        int[] parent = popClipRectPure();
        if (parent != null) {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            if (parent[2] <= 0 || parent[3] <= 0) {
                GL11.glScissor(0, 0, 1, 1);
            } else {
                GL11.glScissor(parent[0], parent[1], parent[2], parent[3]);
            }
        } else {
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
        }
    }

    public static void enableScissor(Minecraft mc, int x, int y, int w, int h) {
        pushClip(mc, x, y, w, h);
    }

    public static void disableScissor() {
        popClip();
    }

    // =========================================================================
    //  内部四边形与九宫格批处理辅助方法（纯 GL_QUADS，零 GL_TRIANGLE_FAN）
    // =========================================================================

    /** 由原版 TextureManager 管理重载和释放。滤镜只在资源上传时设定，不在每个槽位重复修改。 */
    private static final class SkinTexture extends AbstractTexture {
        private final ResourceLocation path;

        SkinTexture(ResourceLocation path) { this.path = path; }

        @Override public void loadTexture(IResourceManager resources) throws IOException {
            var prepared = SKIN_CPU.remove(path);
            CozyTextures.Pixels data;
            try (var stream = resources.getResource(path).getInputStream()) {
                data = CozyTextures.Pixels.read(stream.readAllBytes(), prepared);
            }
            deleteGlTexture();
            glTextureId = allocateLinearClampTexture(data.width(), data.height());
            uploadSubImagePixels(glTextureId, 0, 0, data.width(), data.height(), data.argb());
        }
    }

    private static ITextureObject skinTexture(ResourceLocation path) {
        var manager = Minecraft.getMinecraft().getTextureManager();
        var texture = manager.getTexture(path);
        if (texture == null) {
            manager.loadTexture(path, new SkinTexture(path));
            texture = manager.getTexture(path);
        }
        return texture;
    }

    private static void beginSkin(int texture, int tint) {
        beginTexturedState(texture);
        GL11.glColor4f((tint >> 16 & 255) / 255f, (tint >> 8 & 255) / 255f, (tint & 255) / 255f, (tint >>> 24) / 255f);
        Tessellator.instance.startDrawingQuads();
    }

    private static void endSkin() {
        Tessellator.instance.draw();
        GL11.glColor4f(1, 1, 1, 1);
    }

    /** 一次绑定、一次提交。非正方形素材、图集分区及多帧贴图各自计算 UV。 */
    static void drawCozy(CozyTextures sprite, double x, double y, double w, double h,
                         int tint, double density, int frame) {
        int color = modulateAlpha(tint);
        if (w <= 0 || h <= 0 || color >>> 24 <= 1) return;
        beginSkin(skinTexture(sprite.resource).getGlTextureId(), color);
        emitCozy(sprite, x, y, w, h, density, frame);
        endSkin();
    }

    /** 两套风格都只计算一次库存底槽的 UV，每格一个四边形，全屏一次提交。 */
    static void drawSlotGrid(int columns, int pitch, int count, int insetY) {
        if (columns <= 0 || pitch <= 2 || count <= 0 || activeAlpha <= .004f) return;
        int texture;
        double u0, v0, u1, v1;
        if (RtsTheme.isStoneborn()) {
            var sprite = SkinSprite.SLOT;
            texture = StonebornPack.texture(sprite);
            var r = StonebornPack.external() ? sprite.external : sprite.local;
            u0 = r.u(0);
            v0 = r.v(0);
            u1 = r.u(r.parts());
            v1 = r.v(r.parts());
        } else {
            var sprite = CozyTextures.SLOT;
            texture = skinTexture(sprite.resource).getGlTextureId();
            u0 = sprite.u(0);
            v0 = sprite.v(0, 0);
            u1 = sprite.u(3);
            v1 = sprite.v(3, 0);
        }
        Tessellator t = Tessellator.instance;
        beginSkin(texture, modulateAlpha(0xFFFFFFFF));
        for (int i = 0; i < count; i++) {
            int x = i % columns * pitch + 1;
            int y = i / columns * pitch + 1 - insetY;
            emitRegion(t, x, y, x + pitch - 2, y + pitch - 2, u0, v0, u1, v1);
        }
        endSkin();
    }

    private static void emitCozy(CozyTextures sprite, double x, double y, double w, double h,
                                 double density, int frame) {
        Tessellator t = Tessellator.instance;
        if (sprite.side == 0 || (w == h && (sprite == CozyTextures.SLOT || sprite == CozyTextures.SLOT_ACTIVE))) {
            // 物品栏内的方形原图直接采样，避免密集库存每格多发八个四边形。
            emitRegion(t, x, y, x + w, y + h, sprite.u(0), sprite.v(0, frame), sprite.u(3), sprite.v(3, frame));
            return;
        }
        double scale = sprite.scale(w, h, density);
        double side = scale * sprite.side;
        double y0 = y, v0 = sprite.v(0, frame);
        for (int row = 0; row < 3; row++) {
            double y1 = row == 0 ? y + sprite.top * scale : row == 1 ? y + h - sprite.bottom * scale : y + h;
            double v1 = sprite.v(row + 1, frame);
            double x0 = x, u0 = sprite.u(0);
            for (int col = 0; col < 3; col++) {
                double x1 = col == 0 ? x + side : col == 1 ? x + w - side : x + w;
                double u1 = sprite.u(col + 1);
                emitRegion(t, x0, y0, x1, y1, u0, v0, u1, v1);
                x0 = x1;
                u0 = u1;
            }
            y0 = y1;
            v0 = v1;
        }
    }

    static void drawSkin(SkinSprite sprite, double x, double y, double w, double h, int tint) {
        int color = modulateAlpha(tint);
        if (w <= 0 || h <= 0 || color >>> 24 <= 1) return;
        beginSkin(StonebornPack.texture(sprite), color);
        emitSkin(sprite, x, y, w, h);
        endSkin();
    }

    private static void emitSkin(SkinSprite sprite, double x, double y, double w, double h) {
        Tessellator t = Tessellator.instance;
        var r = StonebornPack.external() ? sprite.external : sprite.local;
        int parts = r.parts();
        if (parts == 1 || w == h && sprite == SkinSprite.SLOT) {
            emitRegion(t, x, y, x + w, y + h, r.u(0), r.v(0), r.u(parts), r.v(parts));
            return;
        }
        double y0 = y, v0 = r.v(0);
        for (int row = 1; row <= parts; row++) {
            double y1 = y + r.at(row, h, r.cap());
            double v1 = r.v(row);
            double x0 = x, u0 = r.u(0);
            for (int col = 1; col <= parts; col++) {
                double x1 = x + r.at(col, w, r.side());
                double u1 = r.u(col);
                if (x1 > x0 && y1 > y0) emitRegion(t, x0, y0, x1, y1, u0, v0, u1, v1);
                x0 = x1;
                u0 = u1;
            }
            y0 = y1;
            v0 = v1;
        }
    }

    private static void emitRegion(Tessellator t, double x0, double y0, double x1, double y1,
                                   double u0, double v0, double u1, double v1) {
        t.addVertexWithUV(x0, y1, 0, u0, v1);
        t.addVertexWithUV(x1, y1, 0, u1, v1);
        t.addVertexWithUV(x1, y0, 0, u1, v0);
        t.addVertexWithUV(x0, y0, 0, u0, v0);
    }

    private static void beginTexturedState(int texId) {
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
    }

    /** Hexagon for material tanks, or a diamond when the taper reaches the centre. */
    public static void drawHexagon(double x, double y, double w, double h, double taper, int argb) {
        int color = modulateAlpha(argb);
        if (w <= 0 || h <= 0 || (color >>> 24) <= 1) return;
        double inset = Math.min(w / 2, Math.max(0, taper));
        drawQuad(x, y, w, h / 2, color, color, inset, 0);
        drawQuad(x, y + h / 2, w, h / 2, color, color, 0, inset);
    }

    public static void drawUpArrow(double cx, double y, double size, int argb) {
        int color = modulateAlpha(argb);
        drawQuad(cx - size, y, size * 2, size, color, color, size, 0);
    }

    private static void drawSolidOrGradientQuad(double x, double y, double w, double h, int topArgb, int botArgb) {
        drawQuad(x, y, w, h, topArgb, botArgb, 0, 0);
    }

    private static void drawQuad(double x, double y, double w, double h, int topArgb, int botArgb,
                                 double topInset, double bottomInset) {
        float a1 = ((topArgb >>> 24) & 0xFF) / 255.0f;
        float r1 = ((topArgb >> 16) & 0xFF) / 255.0f;
        float g1 = ((topArgb >> 8) & 0xFF) / 255.0f;
        float b1 = (topArgb & 0xFF) / 255.0f;
        float a2 = ((botArgb >>> 24) & 0xFF) / 255.0f;
        float r2 = ((botArgb >> 16) & 0xFF) / 255.0f;
        float g2 = ((botArgb >> 8) & 0xFF) / 255.0f;
        float b2 = (botArgb & 0xFF) / 255.0f;

        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);

        boolean grad = (topArgb != botArgb);
        if (grad) GL11.glShadeModel(GL11.GL_SMOOTH);

        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.setColorRGBA_F(r2, g2, b2, a2);
        t.addVertex(x + bottomInset, y + h, 0.0);
        t.addVertex(x + w - bottomInset, y + h, 0.0);
        t.setColorRGBA_F(r1, g1, b1, a1);
        t.addVertex(x + w - topInset, y, 0.0);
        t.addVertex(x + topInset, y, 0.0);
        t.draw();

        if (grad) GL11.glShadeModel(GL11.GL_FLAT);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    private static void drawSquareOutline(double x, double y, double w, double h, double bw, int argb) {
        double b = Math.min(bw, Math.min(w, h) * 0.5);
        drawSolidOrGradientQuad(x, y, w, b, argb, argb);
        drawSolidOrGradientQuad(x, y + h - b, w, b, argb, argb);
        if (h > b * 2.0) {
            drawSolidOrGradientQuad(x, y + b, b, h - b * 2.0, argb, argb);
            drawSolidOrGradientQuad(x + w - b, y + b, b, h - b * 2.0, argb, argb);
        }
    }

    private static void drawSoftShadow(double x, double y, double w, double h, double r, float blur, float alpha) {
        float effAlpha = alpha * activeAlpha;
        if (effAlpha <= 0.004f) return;
        int pad = Math.max(4, Math.min(24, Math.round(blur * 0.55f)));
        int rKey = quantizeRadius(r);
        NinePatch shadow = getShadowPatch(rKey, pad);
        int col = (Math.max(0, Math.min(255, Math.round(effAlpha * 255.0f))) << 24);
        double sx = x - pad;
        double sy = y - pad;
        double sw = w + pad * 2.0;
        double sh = h + pad * 2.0;
        double drawCorner = Math.min(Math.min(sw, sh) * 0.5, shadow.corner);
        drawNinePatch(shadow, sx, sy, sw, sh, drawCorner, col, col, true);
    }

    private static void drawNinePatch(NinePatch patch, double x, double y, double w, double h,
                                      double cornerDraw, int topArgb, int botArgb, boolean drawCenter) {
        if (patch == null || patch.texId == 0 || w <= 0.0 || h <= 0.0) return;

        double cw = Math.min(cornerDraw, w * 0.5);
        double ch = Math.min(cornerDraw, h * 0.5);
        double uC = (double) patch.corner / (double) patch.logicalSize;
        double u1 = 1.0 - uC;

        double x00 = x, x01 = x + cw, x02 = x + w - cw, x03 = x + w;
        double y00 = y, y01 = y + ch, y02 = y + h - ch, y03 = y + h;

        boolean grad = (topArgb != botArgb);
        float a1 = ((topArgb >>> 24) & 0xFF) / 255.0f;
        float r1 = ((topArgb >> 16) & 0xFF) / 255.0f;
        float g1 = ((topArgb >> 8) & 0xFF) / 255.0f;
        float b1 = (topArgb & 0xFF) / 255.0f;
        float a2 = ((botArgb >>> 24) & 0xFF) / 255.0f;
        float r2 = ((botArgb >> 16) & 0xFF) / 255.0f;
        float g2 = ((botArgb >> 8) & 0xFF) / 255.0f;
        float b2 = (botArgb & 0xFF) / 255.0f;

        beginTexturedState(patch.texId);
        if (grad) {
            GL11.glShadeModel(GL11.GL_SMOOTH);
            GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
        } else {
            GL11.glColor4f(r1, g1, b1, a1);
        }

        double invH = 1.0 / Math.max(1e-6, h);
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        for (int row = 0; row < 3; row++) {
            double y0 = (row == 0) ? y00 : ((row == 1) ? y01 : y02);
            double y1 = (row == 0) ? y01 : ((row == 1) ? y02 : y03);
            if (y1 - y0 <= 0.001) continue;
            double v0 = (row == 0) ? 0.0 : ((row == 1) ? uC : u1);
            double v1 = (row == 0) ? uC : ((row == 1) ? u1 : 1.0);

            float fTop = (float) Math.max(0.0, Math.min(1.0, (y0 - y) * invH));
            float fBot = (float) Math.max(0.0, Math.min(1.0, (y1 - y) * invH));
            float rt = r1 + (r2 - r1) * fTop, gt = g1 + (g2 - g1) * fTop, bt = b1 + (b2 - b1) * fTop, at = a1 + (a2 - a1) * fTop;
            float rb = r1 + (r2 - r1) * fBot, gb = g1 + (g2 - g1) * fBot, bb = b1 + (b2 - b1) * fBot, ab = a1 + (a2 - a1) * fBot;

            for (int col = 0; col < 3; col++) {
                if (!drawCenter && row == 1 && col == 1) continue;
                double x0 = (col == 0) ? x00 : ((col == 1) ? x01 : x02);
                double x1 = (col == 0) ? x01 : ((col == 1) ? x02 : x03);
                if (x1 - x0 <= 0.001) continue;
                double u0 = (col == 0) ? 0.0 : ((col == 1) ? uC : u1);
                double uR = (col == 0) ? uC : ((col == 1) ? u1 : 1.0);

                if (grad) t.setColorRGBA_F(rb, gb, bb, ab);
                t.addVertexWithUV(x0, y1, 0.0, u0, v1);
                t.addVertexWithUV(x1, y1, 0.0, uR, v1);
                if (grad) t.setColorRGBA_F(rt, gt, bt, at);
                t.addVertexWithUV(x1, y0, 0.0, uR, v0);
                t.addVertexWithUV(x0, y0, 0.0, u0, v0);
            }
        }
        t.draw();

        if (grad) GL11.glShadeModel(GL11.GL_FLAT);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    // =========================================================================
    //  2x Hi-DPI Java2D 纹理贴图块生成器（每种圆角半径仅缓存一次）
    // =========================================================================

    private static int quantizeRadius(double r) {
        return Math.max(1, Math.min(48, (int) Math.round(r)));
    }

    private static BufferedImage rasterizeFillPatch(int r) {
        int logical = r * 2 + 4;
        int px = logical * PATCH_SCALE;
        BufferedImage img = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.scale(PATCH_SCALE, PATCH_SCALE);
        g.setColor(Color.WHITE);
        g.fill(new RoundRectangle2D.Double(0.0, 0.0, logical, logical, r * 2.0, r * 2.0));
        g.dispose();
        return img;
    }

    private static NinePatch getFillPatch(int r) {
        NinePatch existing = FILL_PATCHES.get(r);
        if (existing != null) return existing;

        BufferedImage img = FILL_CPU.remove(r);
        if (img == null) {
            img = rasterizeFillPatch(r);
        }
        int logical = r * 2 + 4;
        int texId = uploadWhiteAlphaTexture(img);
        NinePatch patch = new NinePatch(texId, logical, r);
        FILL_PATCHES.put(r, patch);
        return patch;
    }

    private static BufferedImage rasterizeStrokePatch(int r, int bwQ) {
        float bw = bwQ * 0.5f;
        int corner = r + 1;
        int logical = corner * 2 + 4;
        int px = logical * PATCH_SCALE;
        BufferedImage img = new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.scale(PATCH_SCALE, PATCH_SCALE);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(bw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        double inset = bw * 0.5;
        double arc = Math.max(0.0, (r - inset) * 2.0);
        g.draw(new RoundRectangle2D.Double(inset, inset, logical - bw, logical - bw, arc, arc));
        g.dispose();
        return img;
    }

    private static NinePatch getStrokePatch(int r, int bwQ) {
        int key = (r << 4) | (bwQ & 0xF);
        NinePatch existing = STROKE_PATCHES.get(key);
        if (existing != null) return existing;

        BufferedImage img = STROKE_CPU.remove(key);
        if (img == null) {
            img = rasterizeStrokePatch(r, bwQ);
        }
        int corner = r + 1;
        int logical = corner * 2 + 4;
        int texId = uploadWhiteAlphaTexture(img);
        NinePatch patch = new NinePatch(texId, logical, corner);
        STROKE_PATCHES.put(key, patch);
        return patch;
    }

    private static BufferedImage rasterizeShadowPatch(int r, int pad) {
        int corner = pad + r;
        int logical = corner * 2 + 6;
        BufferedImage mask = new BufferedImage(logical, logical, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = mask.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.fill(new RoundRectangle2D.Double(pad, pad, logical - pad * 2.0, logical - pad * 2.0, r * 2.0, r * 2.0));
        g.dispose();

        int[] pixels = new int[logical * logical];
        mask.getRGB(0, 0, logical, logical, pixels, 0, logical);
        float[] a = new float[logical * logical];
        float[] tmp = new float[logical * logical];
        for (int i = 0; i < pixels.length; i++) {
            a[i] = ((pixels[i] >>> 24) & 0xFF) / 255.0f;
        }
        int blurR = Math.max(1, (int) Math.round(pad * 0.42));
        for (int pass = 0; pass < 3; pass++) {
            boxBlurH(a, tmp, logical, logical, blurR);
            boxBlurV(tmp, a, logical, logical, blurR);
        }
        for (int i = 0; i < pixels.length; i++) {
            int ai = Math.max(0, Math.min(255, Math.round(a[i] * 255.0f)));
            pixels[i] = (ai << 24) | 0x00FFFFFF;
        }
        mask.setRGB(0, 0, logical, logical, pixels, 0, logical);
        return mask;
    }

    private static NinePatch getShadowPatch(int r, int pad) {
        int key = (r << 8) | (pad & 0xFF);
        NinePatch existing = SHADOW_PATCHES.get(key);
        if (existing != null) return existing;

        BufferedImage mask = SHADOW_CPU.remove(key);
        if (mask == null) {
            mask = rasterizeShadowPatch(r, pad);
        }
        int corner = pad + r;
        int logical = corner * 2 + 6;
        int texId = uploadDirectArgbTexture(mask);
        NinePatch patch = new NinePatch(texId, logical, corner);
        SHADOW_PATCHES.put(key, patch);
        return patch;
    }

    private static BufferedImage rasterizeCircleRing() {
        int sz = 128;
        BufferedImage img = new BufferedImage(sz, sz, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(3.0f));
        g.draw(new Ellipse2D.Double(3.0, 3.0, sz - 6.0, sz - 6.0));
        g.dispose();
        return img;
    }

    private static int getCircleRingTex() {
        if (circleRingTexId != 0) return circleRingTexId;
        BufferedImage img = circleRingCpuImg;
        circleRingCpuImg = null;
        if (img == null) {
            img = rasterizeCircleRing();
        }
        circleRingTexId = uploadWhiteAlphaTexture(img);
        return circleRingTexId;
    }

    /** 在后台只准备当前风格。外置包的启用顺序和实际数据由渲染线程核对。 */
    private static int prewarmSkinCpu() {
        if (RtsTheme.isStoneborn()) {
            StonebornPack.prewarm();
            return 1;
        }
        int count = 0;
        for (var sprite : CozyTextures.values()) {
            var path = sprite.resource;
            if (SKIN_CPU.containsKey(path)) continue;
            try (var input = CozyTextures.class.getResourceAsStream("/assets/gtnhrts/" + path.getResourcePath())) {
                if (input == null) continue;
                SKIN_CPU.put(path, CozyTextures.Pixels.read(input.readAllBytes(), null));
                count++;
            } catch (IOException ignored) {
                // 开发环境或资源包可能只在 Minecraft 资源管理器中提供此图片，首次绘制时再载入。
            }
        }
        return count;
    }

    /** 后台仅计算像素。所有纹理上传都在渲染线程进行。 */
    static int prewarmCommonPatchesCpu() {
        int count = prewarmSkinCpu();
        int[] fillRadii = { 1, 2, 3, 4, 6, 7, 8, 9, 10, 12, 14, 16, 18, 19, 20 };
        for (int r : fillRadii) {
            if (!FILL_CPU.containsKey(r)) {
                FILL_CPU.put(r, rasterizeFillPatch(r));
                count++;
            }
        }
        int[][] strokes = {
                { 7, 2 }, { 8, 2 }, { 8, 3 }, { 9, 2 }, { 10, 2 },
                { 12, 2 }, { 14, 2 }, { 16, 2 }, { 18, 2 }, { 19, 2 }, { 20, 2 }
        };
        for (int[] s : strokes) {
            int key = (s[0] << 4) | (s[1] & 0xF);
            if (!STROKE_CPU.containsKey(key)) {
                STROKE_CPU.put(key, rasterizeStrokePatch(s[0], s[1]));
                count++;
            }
        }
        int[][] shadows = {
                { 16, 14 }, { 16, 15 }, { 14, 14 }, { 12, 14 }, { 18, 14 }, { 20, 14 },
                { 12, 11 }, { 10, 10 }, { 12, 10 }, { 14, 10 }, { 18, 10 }, { 19, 10 },
                { 10, 9 }, { 12, 9 }, { 14, 9 }, { 9, 8 }, { 10, 8 }, { 14, 7 }, { 8, 4 }, { 7, 4 }
        };
        for (int[] sh : shadows) {
            int key = (sh[0] << 8) | (sh[1] & 0xFF);
            if (!SHADOW_CPU.containsKey(key)) {
                SHADOW_CPU.put(key, rasterizeShadowPatch(sh[0], sh[1]));
                count++;
            }
        }
        if (circleRingCpuImg == null) {
            circleRingCpuImg = rasterizeCircleRing();
            count++;
        }
        return count;
    }

    /** 当仍有预光栅化 CPU 贴图块等待渲染线程按预算上传至 GPU 时返回 true。 */
    static boolean hasPendingPatchUploads() {
        return StonebornPack.pending() || !SKIN_CPU.isEmpty() || !FILL_CPU.isEmpty() || !STROKE_CPU.isEmpty() || !SHADOW_CPU.isEmpty()
                || (circleRingCpuImg != null && circleRingTexId == 0);
    }

    /** 仅限渲染线程：在 {@code deadlineNs} 时间预算内将预光栅化九宫格贴图块上传至 GL。 */
    static int uploadPendingPatchesBudgeted(long deadlineNs) {
        int uploaded = 0;
        if (RtsTheme.isStoneborn()) {
            if (!SKIN_CPU.isEmpty()) SKIN_CPU.clear();
            if (StonebornPack.pending()) {
                StonebornPack.warmOnRenderThread();
                uploaded++;
            }
        } else if (StonebornPack.pending()) StonebornPack.clearPending();
        for (var path : SKIN_CPU.keySet()) {
            if (uploaded > 0 && System.nanoTime() >= deadlineNs) return uploaded;
            skinTexture(path);
            // 若玩家比预热更早打开界面，该纹理已存在且不会经过 loadTexture。
            SKIN_CPU.remove(path);
            uploaded++;
        }
        for (Iterator<Map.Entry<Integer, BufferedImage>> it = FILL_CPU.entrySet().iterator(); it.hasNext(); ) {
            if (uploaded > 0 && System.nanoTime() >= deadlineNs) return uploaded;
            Map.Entry<Integer, BufferedImage> e = it.next();
            int r = e.getKey().intValue();
            BufferedImage img = FILL_CPU.remove(r);
            if (img != null && !FILL_PATCHES.containsKey(r)) {
                int logical = r * 2 + 4;
                FILL_PATCHES.put(r, new NinePatch(uploadWhiteAlphaTexture(img), logical, r));
                uploaded++;
            }
        }
        for (Iterator<Map.Entry<Integer, BufferedImage>> it = STROKE_CPU.entrySet().iterator(); it.hasNext(); ) {
            if (uploaded > 0 && System.nanoTime() >= deadlineNs) return uploaded;
            Map.Entry<Integer, BufferedImage> e = it.next();
            int key = e.getKey().intValue();
            BufferedImage img = STROKE_CPU.remove(key);
            if (img != null && !STROKE_PATCHES.containsKey(key)) {
                int r = key >>> 4;
                int corner = r + 1;
                int logical = corner * 2 + 4;
                STROKE_PATCHES.put(key, new NinePatch(uploadWhiteAlphaTexture(img), logical, corner));
                uploaded++;
            }
        }
        for (Iterator<Map.Entry<Integer, BufferedImage>> it = SHADOW_CPU.entrySet().iterator(); it.hasNext(); ) {
            if (uploaded > 0 && System.nanoTime() >= deadlineNs) return uploaded;
            Map.Entry<Integer, BufferedImage> e = it.next();
            int key = e.getKey().intValue();
            BufferedImage img = SHADOW_CPU.remove(key);
            if (img != null && !SHADOW_PATCHES.containsKey(key)) {
                int r = key >>> 8;
                int pad = key & 0xFF;
                int corner = pad + r;
                int logical = corner * 2 + 6;
                SHADOW_PATCHES.put(key, new NinePatch(uploadDirectArgbTexture(img), logical, corner));
                uploaded++;
            }
        }
        if (circleRingTexId == 0 && circleRingCpuImg != null && (uploaded == 0 || System.nanoTime() < deadlineNs)) {
            getCircleRingTex();
            uploaded++;
        }
        return uploaded;
    }

    private static void boxBlurH(float[] src, float[] dst, int w, int h, int r) {
        float inv = 1.0f / (r * 2 + 1);
        for (int y = 0; y < h; y++) {
            int row = y * w;
            float sum = 0f;
            for (int dx = -r; dx <= r; dx++) {
                int sx = Math.max(0, Math.min(w - 1, dx));
                sum += src[row + sx];
            }
            for (int x = 0; x < w; x++) {
                dst[row + x] = sum * inv;
                int addX = Math.min(w - 1, x + r + 1);
                int subX = Math.max(0, x - r);
                sum += src[row + addX] - src[row + subX];
            }
        }
    }

    private static void boxBlurV(float[] src, float[] dst, int w, int h, int r) {
        float inv = 1.0f / (r * 2 + 1);
        for (int x = 0; x < w; x++) {
            float sum = 0f;
            for (int dy = -r; dy <= r; dy++) {
                int sy = Math.max(0, Math.min(h - 1, dy));
                sum += src[sy * w + x];
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = sum * inv;
                int addY = Math.min(h - 1, y + r + 1);
                int subY = Math.max(0, y - r);
                sum += src[addY * w + x] - src[subY * w + x];
            }
        }
    }

    // =========================================================================
    //  零分配抖动的增量式 GL 纹理上传辅助方法（仅限渲染线程）
    // =========================================================================

    private static int[] borrowPixelScratch(int count) {
        if (uploadPixelScratch == null || uploadPixelScratch.length < count) {
            uploadPixelScratch = new int[Math.max(4096, count)];
        }
        return uploadPixelScratch;
    }

    private static IntBuffer borrowDirectIntBuffer(int count) {
        if (uploadDirectBuf == null || uploadDirectBuf.capacity() < count) {
            int cap = Math.max(4096, count);
            uploadDirectBuf = ByteBuffer.allocateDirect(cap * 4).order(ByteOrder.nativeOrder()).asIntBuffer();
        }
        uploadDirectBuf.clear();
        return uploadDirectBuf;
    }

    /** 仅限渲染线程：一次性分配带线性过滤与边缘钳制（clamp-to-edge）的 2D RGBA 纹理。 */
    static int allocateLinearClampTexture(int width, int height) {
        return allocateClampTexture(width, height, GL11.GL_LINEAR);
    }

    static int allocateClampTexture(int width, int height, int filter) {
        int texId = TextureUtil.glGenTextures();
        TextureUtil.allocateTexture(texId, width, height);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        return texId;
    }

    /**
     * 仅限渲染线程：将 {@link BufferedImage} 的子矩形拷贝至可复用的暂存缓冲区，
     * 可选将 RGB 归一化为纯白（保留精确抗锯齿 Alpha，使 GL_LINEAR 绝不产生暗边光晕）。
     */
    static int[] extractSubPixels(BufferedImage img, int x, int y, int w, int h, boolean whiteAlphaOnly) {
        int count = w * h;
        int[] pixels = borrowPixelScratch(count);
        if (img.getType() == BufferedImage.TYPE_INT_ARGB
                && img.getRaster().getDataBuffer() instanceof DataBufferInt) {
            int[] src = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
            int stride = img.getWidth();
            int dstOff = 0;
            for (int row = 0; row < h; row++) {
                int srcOff = (y + row) * stride + x;
                if (whiteAlphaOnly) {
                    for (int col = 0; col < w; col++) {
                        pixels[dstOff++] = (src[srcOff + col] & 0xFF000000) | 0x00FFFFFF;
                    }
                } else {
                    System.arraycopy(src, srcOff, pixels, dstOff, w);
                    dstOff += w;
                }
            }
        } else {
            img.getRGB(x, y, w, h, pixels, 0, w);
            if (whiteAlphaOnly) {
                for (int i = 0; i < count; i++) {
                    pixels[i] = (pixels[i] & 0xFF000000) | 0x00FFFFFF;
                }
            }
        }
        return pixels;
    }

    /**
     * 仅限渲染线程：通过 {@code GL11.glTexSubImage2D} 将预提取的 ARGB 像素上传至已分配纹理的子矩形
     * （消除 16MB 堆内存抖动；100% 原生兼容 OpenGL 与 Angelica Vulkan）。
     */
    static void uploadSubImagePixels(int texId, int x, int y, int w, int h, int[] pixels) {
        if (texId == 0 || pixels == null || w <= 0 || h <= 0) return;
        int count = w * h;
        IntBuffer buf = borrowDirectIntBuffer(count);
        buf.put(pixels, 0, count);
        buf.flip();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
        GL11.glPixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 4);
        GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, x, y, w, h,
                GL12.GL_BGRA, GL12.GL_UNSIGNED_INT_8_8_8_8_REV, buf);
    }

    /**
     * 将 RGB 归一化为纯白（保留精确抗锯齿 Alpha），防止 GL_LINEAR 在浅色主题边框或柔和阴影边缘
     * 产生暗色黑边光晕，并在不分配 16MB 临时数组的前提下完成上传。
     */
    static int uploadWhiteAlphaTexture(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int[] pixels = extractSubPixels(img, 0, 0, w, h, true);
        int texId = allocateLinearClampTexture(w, h);
        uploadSubImagePixels(texId, 0, 0, w, h, pixels);
        return texId;
    }

    private static int uploadDirectArgbTexture(BufferedImage img) {
        int w = img.getWidth();
        int h = img.getHeight();
        int[] pixels = extractSubPixels(img, 0, 0, w, h, false);
        int texId = allocateLinearClampTexture(w, h);
        uploadSubImagePixels(texId, 0, 0, w, h, pixels);
        return texId;
    }
}
