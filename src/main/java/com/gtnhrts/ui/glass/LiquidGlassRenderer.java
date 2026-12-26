package com.gtnhrts.ui.glass;

import com.gtnhrts.ui.core.geometry.UiRect;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureUtil;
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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 纯原生 OpenGL + Angelica Vulkan（{@code SDL_GPU}）兼容的 TRM-UI Hi-DPI 2D 矢量渲染器。
 *
 * <p>采用 2x Hi-DPI Java2D 抗锯齿九宫格（9-slice）纹理，通过 Minecraft 自带的
 * {@link TextureUtil#uploadTextureImageAllocate} 上传，并严格以标准
 * {@link Tessellator#startDrawingQuads()} 批次绘制——零 Skija、零 JNI、零自定义着色器、
 * 零 {@code GL_TRIANGLE_FAN}/{@code GL_LINE_LOOP} 兼容性隐患，100% 兼容
 * OpenGL 与 Angelica 2.2+ {@code SDL_GPU} Vulkan。</p>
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
    private static int waveColor = 0xFF4AA3F0;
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

    private static int blueprintGridTexId = 0;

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

    /** 45° 切角实心填充（单 Tessellator 批次）。 */
    public static void chamferFill(double x, double y, double w, double h, double cut, int corners, int argb) {
        if (w <= 0.0 || h <= 0.0 || activeAlpha <= 0.004f) return;
        int col = modulateAlpha(argb);
        if (((col >>> 24) & 0xFF) <= 1) return;
        double c = Math.max(0.0, Math.min(cut, Math.min(w, h) * 0.5));
        if (c <= 0.01 || corners == 0) {
            drawSolidOrGradientQuad(x, y, w, h, col, col);
            return;
        }
        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        setTessColor(t, col);
        emitChamfer(t, x, y, w, h, c, corners);
        t.draw();
        endFlatQuadBatch();
    }

    /** One draw call for all visible inventory count plates. Null entries are empty cells. */
    public static void chamferBatch(UiRect[] boxes, double cut, int corners, int argb) {
        int col = modulateAlpha(argb);
        if (activeAlpha <= 0.004f || col >>> 24 <= 1) return;
        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        setTessColor(t, col);
        for (UiRect box : boxes) {
            if (box == null) continue;
            double w = box.getWidth(), h = box.getHeight();
            double c = Math.max(0, Math.min(cut, Math.min(w, h) * .5));
            emitChamfer(t, box.getX(), box.getY(), w, h, c, corners);
        }
        t.draw();
        endFlatQuadBatch();
    }

    private static void emitChamfer(Tessellator t, double x, double y, double w, double h, double c, int corners) {
        double tl = (corners & CORNER_TL) != 0 ? c : 0.0;
        double tr = (corners & CORNER_TR) != 0 ? c : 0.0;
        double br = (corners & CORNER_BR) != 0 ? c : 0.0;
        double bl = (corners & CORNER_BL) != 0 ? c : 0.0;
        double topBand = Math.max(tl, tr);
        double botBand = Math.max(bl, br);
        if (topBand > 0.001) {
            emitQuad(t, x, y + topBand, x + w, y + topBand, x + w - tr, y, x + tl, y);
        }
        double midH = h - topBand - botBand;
        if (midH > 0.001) {
            emitRect(t, x, y + topBand, w, midH);
        }
        if (botBand > 0.001) {
            emitQuad(t, x + bl, y + h, x + w - br, y + h, x + w, y + h - botBand, x, y + h - botBand);
        }
    }

    /** 带垂直渐变的 45° 切角填充（单 Tessellator 批次，供导航页签 accentSoft 渐隐使用）。 */
    public static void chamferFillGradient(double x, double y, double w, double h, double cut, int corners,
                                           int topArgb, int botArgb) {
        if (w <= 0.0 || h <= 0.0 || activeAlpha <= 0.004f) return;
        int topM = modulateAlpha(topArgb);
        int botM = modulateAlpha(botArgb);
        if (((topM >>> 24) & 0xFF) <= 1 && ((botM >>> 24) & 0xFF) <= 1) return;
        if (topM == botM) {
            chamferFill(x, y, w, h, cut, corners, topArgb);
            return;
        }
        double c = Math.max(0.0, Math.min(cut, Math.min(w, h) * 0.5));
        if (c <= 0.01 || corners == 0) {
            drawSolidOrGradientQuad(x, y, w, h, topM, botM);
            return;
        }
        double tl = (corners & CORNER_TL) != 0 ? c : 0.0;
        double tr = (corners & CORNER_TR) != 0 ? c : 0.0;
        double br = (corners & CORNER_BR) != 0 ? c : 0.0;
        double bl = (corners & CORNER_BL) != 0 ? c : 0.0;
        double topBand = Math.max(tl, tr);
        double botBand = Math.max(bl, br);
        int midTopCol = RtsTheme.blendColor(topM, botM, (float) (topBand / h));
        int midBotCol = RtsTheme.blendColor(topM, botM, (float) ((h - botBand) / h));

        beginFlatQuadBatch();
        GL11.glShadeModel(GL11.GL_SMOOTH);
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        if (topBand > 0.001) {
            setTessColor(t, midTopCol);
            t.addVertex(x, y + topBand, 0.0);
            t.addVertex(x + w, y + topBand, 0.0);
            setTessColor(t, topM);
            t.addVertex(x + w - tr, y, 0.0);
            t.addVertex(x + tl, y, 0.0);
        }
        double midH = h - topBand - botBand;
        if (midH > 0.001) {
            setTessColor(t, midBotCol);
            t.addVertex(x, y + h - botBand, 0.0);
            t.addVertex(x + w, y + h - botBand, 0.0);
            setTessColor(t, midTopCol);
            t.addVertex(x + w, y + topBand, 0.0);
            t.addVertex(x, y + topBand, 0.0);
        }
        if (botBand > 0.001) {
            setTessColor(t, botM);
            t.addVertex(x + bl, y + h, 0.0);
            t.addVertex(x + w - br, y + h, 0.0);
            setTessColor(t, midBotCol);
            t.addVertex(x + w, y + h - botBand, 0.0);
            t.addVertex(x, y + h - botBand, 0.0);
        }
        t.draw();
        GL11.glShadeModel(GL11.GL_FLAT);
        endFlatQuadBatch();
    }

    private static void emitChamferRing(Tessellator t, double x, double y, double w, double h,
                                        double cut, int corners, double thick, int hiCol, int loCol) {
        if (w < thick * 2.0 || h < thick * 2.0) return;
        double c = Math.max(0.0, Math.min(cut, Math.min(w, h) * 0.5));
        double tl = (corners & CORNER_TL) != 0 ? c : 0.0;
        double tr = (corners & CORNER_TR) != 0 ? c : 0.0;
        double br = (corners & CORNER_BR) != 0 ? c : 0.0;
        double bl = (corners & CORNER_BL) != 0 ? c : 0.0;
        boolean hasHi = ((hiCol >>> 24) & 0xFF) > 1;
        boolean hasLo = ((loCol >>> 24) & 0xFF) > 1;
        if (hasHi) {
            setTessColor(t, hiCol);
            emitRect(t, x + tl, y, w - tl - tr, thick);
            emitRect(t, x, y + tl, thick, h - tl - bl);
            if (tl > 0.01) {
                emitQuad(t, x, y + tl, x + thick, y + tl, x + tl, y + thick, x + tl, y);
            }
            if (tr > 0.01 && hiCol == loCol) {
                emitQuad(t, x + w - tr, y, x + w - tr, y + thick, x + w - thick, y + tr, x + w, y + tr);
            }
        }
        if (hasLo) {
            setTessColor(t, loCol);
            emitRect(t, x + bl, y + h - thick, w - bl - br, thick);
            emitRect(t, x + w - thick, y + tr, thick, h - tr - br);
            if (br > 0.01) {
                emitQuad(t, x + w - br, y + h, x + w, y + h - br, x + w - thick, y + h - br, x + w - br, y + h - thick);
            }
            if (bl > 0.01) {
                emitQuad(t, x, y + h - bl, x + bl, y + h, x + bl, y + h - thick, x + thick, y + h - bl);
            }
            if (tr > 0.01 && hiCol != loCol) {
                emitQuad(t, x + w - tr, y, x + w - tr, y + thick, x + w - thick, y + tr, x + w, y + tr);
            }
        }
    }

    /** 浮雕双线切角边框：外侧 1px 暗线 + 内侧 1px 明暗斜面线（单 Tessellator 批次）。 */
    public static void chamferFrame(double x, double y, double w, double h, double cut, int corners,
                                    int outer, int bevelHi, int bevelLo, boolean raised) {
        if (w < 3.0 || h < 3.0 || activeAlpha <= 0.004f) return;
        int outM = modulateAlpha(outer);
        int hiM = modulateAlpha(raised ? bevelHi : bevelLo);
        int loM = modulateAlpha(raised ? bevelLo : bevelHi);
        if (((outM >>> 24) & 0xFF) <= 1 && ((hiM >>> 24) & 0xFF) <= 1 && ((loM >>> 24) & 0xFF) <= 1) return;

        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        if (((outM >>> 24) & 0xFF) > 1) {
            emitChamferRing(t, x, y, w, h, cut, corners, 1.0, outM, outM);
        }
        if (w >= 5.0 && h >= 5.0 && (((hiM >>> 24) & 0xFF) > 1 || ((loM >>> 24) & 0xFF) > 1)) {
            emitChamferRing(t, x + 1.0, y + 1.0, w - 2.0, h - 2.0, Math.max(0.0, cut - 1.0), corners, 1.0, hiM, loM);
        }
        t.draw();
        endFlatQuadBatch();
    }

    /** 单线切角描边（用于外扩焦点光晕、悬停提示无斜面外框、拖放目标外线）。 */
    public static void chamferOutline(double x, double y, double w, double h, double cut, int corners,
                                      double thickness, int argb) {
        if (w < 2.0 || h < 2.0 || thickness <= 0.0 || activeAlpha <= 0.004f) return;
        int col = modulateAlpha(argb);
        if (((col >>> 24) & 0xFF) <= 1) return;
        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        emitChamferRing(t, x, y, w, h, cut, corners, thickness, col, col);
        t.draw();
        endFlatQuadBatch();
    }

    /** 取景角（统一选中语言）：四角 L 形强调角标，切角处沿 45° 折行（单 Tessellator 批次）。 */
    public static void cornerBrackets(double x, double y, double w, double h,
                                      double arm, double thickness, double cut, int argb) {
        cornerBrackets(x, y, w, h, arm, thickness, cut, CORNERS_DIAG, argb);
    }

    public static void cornerBrackets(double x, double y, double w, double h,
                                      double arm, double thickness, double cut, int corners, int argb) {
        if (w < 4.0 || h < 4.0 || activeAlpha <= 0.004f) return;
        int col = modulateAlpha(argb);
        if (((col >>> 24) & 0xFF) <= 1) return;
        double a = Math.max(3.0, Math.min(arm, Math.min(w, h) * 0.5));
        double th = Math.max(1.0, thickness);
        double c = Math.max(0.0, Math.min(cut, Math.min(w, h) * 0.45));
        boolean tl = (corners & CORNER_TL) != 0 && c > 0.01;
        boolean tr = (corners & CORNER_TR) != 0 && c > 0.01;
        boolean br = (corners & CORNER_BR) != 0 && c > 0.01;
        boolean bl = (corners & CORNER_BL) != 0 && c > 0.01;
        double leg = Math.max(1.5, a - c * 0.5);

        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        setTessColor(t, col);

        // TL
        if (tl) {
            emitQuad(t, x, y + c, x + th, y + c, x + c, y + th, x + c, y);
            emitRect(t, x + c, y, leg, th);
            emitRect(t, x, y + c, th, leg);
        } else {
            emitRect(t, x, y, a, th);
            emitRect(t, x, y, th, a);
        }
        // TR
        if (tr) {
            emitQuad(t, x + w - c, y, x + w - c, y + th, x + w - th, y + c, x + w, y + c);
            emitRect(t, x + w - c - leg, y, leg, th);
            emitRect(t, x + w - th, y + c, th, leg);
        } else {
            emitRect(t, x + w - a, y, a, th);
            emitRect(t, x + w - th, y, th, a);
        }
        // BR
        if (br) {
            emitQuad(t, x + w - c, y + h, x + w, y + h - c, x + w - th, y + h - c, x + w - c, y + h - th);
            emitRect(t, x + w - c - leg, y + h - th, leg, th);
            emitRect(t, x + w - th, y + h - c - leg, th, leg);
        } else {
            emitRect(t, x + w - a, y + h - th, a, th);
            emitRect(t, x + w - th, y + h - a, th, a);
        }
        // BL
        if (bl) {
            emitQuad(t, x, y + h - c, x + c, y + h, x + c, y + h - th, x + th, y + h - c);
            emitRect(t, x + c, y + h - th, leg, th);
            emitRect(t, x, y + h - c - leg, th, leg);
        } else {
            emitRect(t, x, y + h - th, a, th);
            emitRect(t, x, y + h - a, th, a);
        }

        t.draw();
        endFlatQuadBatch();
    }

    /** 警示斜纹：45° 方向 4px 宽交替条纹（单 Tessellator 批次，几何精确裁切到 [x, x+w]×[y, y+h]）。 */
    public static void hazardStrip(double x, double y, double w, double h, int hazardA, int hazardB, float alpha) {
        if (w <= 0.0 || h <= 0.0 || activeAlpha <= 0.004f) return;
        int colA = modulateAlpha(RtsTheme.withAlpha(hazardA, alpha));
        int colB = modulateAlpha(RtsTheme.withAlpha(hazardB, alpha));
        if (((colA >>> 24) & 0xFF) <= 1 && ((colB >>> 24) & 0xFF) <= 1) return;

        final double stripeW = 4.0;
        final double period = stripeW * 2.0;
        double start = -h;
        double end = w + period;

        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        // 先铺 B 底色，再按 45° 叠加 A 斜纹条（零锯齿，完全贴合任意宽度矩形）
        if (((colB >>> 24) & 0xFF) > 1) {
            setTessColor(t, colB);
            emitRect(t, x, y, w, h);
        }
        if (((colA >>> 24) & 0xFF) > 1) {
            setTessColor(t, colA);
            double[] px = new double[8];
            double[] py = new double[8];
            double[] qx = new double[8];
            double[] qy = new double[8];
            for (double s = start; s < end; s += period) {
                // 45° 平行四边形（局部坐标 [0..w]×[0..h]）
                px[0] = s;            py[0] = 0.0;
                px[1] = s + stripeW;  py[1] = 0.0;
                px[2] = s + stripeW + h; py[2] = h;
                px[3] = s + h;        py[3] = h;
                int n = clipPolyX(px, py, 4, 0.0, true, qx, qy);
                n = clipPolyX(qx, qy, n, w, false, px, py);
                if (n < 3) continue;
                if (n == 3) {
                    emitQuad(t, x + px[0], y + py[0], x + px[1], y + py[1],
                            x + px[2], y + py[2], x + px[2], y + py[2]);
                } else if (n == 4) {
                    emitQuad(t, x + px[0], y + py[0], x + px[1], y + py[1],
                            x + px[2], y + py[2], x + px[3], y + py[3]);
                } else {
                    emitQuad(t, x + px[0], y + py[0], x + px[1], y + py[1],
                            x + px[2], y + py[2], x + px[3], y + py[3]);
                    emitQuad(t, x + px[0], y + py[0], x + px[3], y + py[3],
                            x + px[4], y + py[4], x + px[n > 5 ? 5 : 4], y + py[n > 5 ? 5 : 4]);
                }
            }
        }
        t.draw();
        endFlatQuadBatch();
    }

    private static int clipPolyX(double[] inX, double[] inY, int n, double edgeX, boolean keepGreater,
                                 double[] outX, double[] outY) {
        if (n == 0) return 0;
        int outN = 0;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            double x1 = inX[i], y1 = inY[i];
            double x2 = inX[j], y2 = inY[j];
            boolean in1 = keepGreater ? x1 >= edgeX : x1 <= edgeX;
            boolean in2 = keepGreater ? x2 >= edgeX : x2 <= edgeX;
            if (in1) {
                outX[outN] = x1; outY[outN] = y1; outN++;
            }
            if (in1 != in2) {
                double denom = x2 - x1;
                double t = Math.abs(denom) < 1e-9 ? 0.0 : (edgeX - x1) / denom;
                outX[outN] = edgeX;
                outY[outN] = y1 + (y2 - y1) * t;
                outN++;
            }
        }
        return outN;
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

    /** 窗口与弹窗四角内侧的 2×2 铆点（距切角斜边 3px，单批次）。 */
    public static void drawRivets(double x, double y, double w, double h, double cut, int argb) {
        if (w < 24.0 || h < 24.0 || activeAlpha <= 0.004f) return;
        int col = modulateAlpha(argb);
        if (((col >>> 24) & 0xFF) <= 1) return;
        double off = Math.max(4.0, cut * 0.5 + 3.0);
        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        setTessColor(t, col);
        emitRect(t, x + off, y + off, 2.0, 2.0);
        emitRect(t, x + w - off - 2.0, y + off, 2.0, 2.0);
        emitRect(t, x + w - off - 2.0, y + h - off - 2.0, 2.0, 2.0);
        emitRect(t, x + off, y + h - off - 2.0, 2.0, 2.0);
        t.draw();
        endFlatQuadBatch();
    }

    /** 凹槽分隔线：1px 暗线 + 紧邻 1px 高光线（单批次）。 */
    public static void drawGrooveLine(double x, double y, double length, boolean horizontal,
                                      int darkArgb, int lightArgb) {
        if (length <= 0.0 || activeAlpha <= 0.004f) return;
        int d = modulateAlpha(darkArgb);
        int l = modulateAlpha(lightArgb);
        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        if (((d >>> 24) & 0xFF) > 1) {
            setTessColor(t, d);
            if (horizontal) emitRect(t, x, y, length, 1.0);
            else emitRect(t, x, y, 1.0, length);
        }
        if (((l >>> 24) & 0xFF) > 1) {
            setTessColor(t, l);
            if (horizontal) emitRect(t, x, y + 1.0, length, 1.0);
            else emitRect(t, x + 1.0, y, 1.0, length);
        }
        t.draw();
        endFlatQuadBatch();
    }

    /** 两端 45° 切角的 3px 强调条（用于激活页签底条、选中列表行左侧条、Toast 左侧条）。 */
    public static void drawChamferBar(double x, double y, double w, double h, boolean horizontal, int argb) {
        if (w <= 0.0 || h <= 0.0 || activeAlpha <= 0.004f) return;
        int col = modulateAlpha(argb);
        if (((col >>> 24) & 0xFF) <= 1) return;
        beginFlatQuadBatch();
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        setTessColor(t, col);
        if (horizontal) {
            double c = Math.min(h, w * 0.25);
            emitQuad(t, x, y + h, x + w, y + h, x + w - c, y, x + c, y);
        } else {
            double c = Math.min(w, h * 0.25);
            emitQuad(t, x, y + h, x + w, y + h - c, x + w, y + c, x, y);
        }
        t.draw();
        endFlatQuadBatch();
    }

    /** 窗口正文空白区的 8px 间距 1px 蓝图点阵（深色主题 3% 透明度，单四边形重复纹理）。 */
    public static void drawBlueprintGrid(double x, double y, double w, double h, int dotArgb) {
        if (w <= 8.0 || h <= 8.0 || activeAlpha <= 0.004f) return;
        int col = modulateAlpha(dotArgb);
        int alpha = (col >>> 24) & 0xFF;
        if (alpha <= 0) return;

        GL11.glEnable(GL11.GL_TEXTURE_2D);
        if (blueprintGridTexId == 0) {
            BufferedImage tile = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
            tile.setRGB(0, 0, 0xFFFFFFFF);
            blueprintGridTexId = TextureUtil.glGenTextures();
            TextureUtil.uploadTextureImageAllocate(blueprintGridTexId, tile, false, false);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, blueprintGridTexId);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        } else {
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, blueprintGridTexId);
        }
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_LIGHTING);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(((col >> 16) & 255) / 255f, ((col >> 8) & 255) / 255f, (col & 255) / 255f, alpha / 255f);
        double u = w / 8.0, v = h / 8.0;
        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.addVertexWithUV(x, y + h, 0.0, 0.0, v);
        t.addVertexWithUV(x + w, y + h, 0.0, u, v);
        t.addVertexWithUV(x + w, y, 0.0, u, 0.0);
        t.addVertexWithUV(x, y, 0.0, 0.0, 0.0);
        t.draw();
        GL11.glColor4f(1f, 1f, 1f, 1f);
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

    /**
     * 在后台纯 CPU 预光栅化常用的 TRM-UI 九宫格填充、细线描边与三趟高斯阴影贴图块
     * （零 OpenGL 调用；100% 线程安全且支持无头测试）。
     */
    static int prewarmCommonPatchesCpu() {
        int count = 0;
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
        return !FILL_CPU.isEmpty() || !STROKE_CPU.isEmpty() || !SHADOW_CPU.isEmpty()
                || (circleRingCpuImg != null && circleRingTexId == 0);
    }

    /** 仅限渲染线程：在 {@code deadlineNs} 时间预算内将预光栅化九宫格贴图块上传至 GL。 */
    static int uploadPendingPatchesBudgeted(long deadlineNs) {
        int uploaded = 0;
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
        int texId = TextureUtil.glGenTextures();
        TextureUtil.allocateTexture(texId, width, height);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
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
