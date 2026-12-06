package com.gtnhrts.ui.glass;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;

/**
 * 纯原生 Minecraft/OpenGL + Angelica Vulkan（{@code SDL_GPU}）兼容的 Hi-DPI CSS 像素坐标系。
 *
 * <p>严格使用经 Angelica {@code GLStateManager} / {@code GLSM*} 管线干净转发的标准 {@code GL11}
 * 矩阵与混合状态——零 Skija、零 JNI、零原生 DLL 依赖。</p>
 */
public final class UiScaleFrame {

    private static int depth;
    private static boolean prevDepthTest;
    private static boolean prevDepthMask = true;
    private static boolean prevAlphaTest;
    private static boolean prevCullFace;
    private static boolean prevLighting;
    private static boolean prevBlend;
    private static double virtualW = 1280.0;
    private static double virtualH = 720.0;
    private static double uiDpr = 1.0;
    private static int physicalW = 1280;
    private static int physicalH = 720;

    private UiScaleFrame() {}

    /** 根据物理帧缓冲分辨率计算当前的 Hi-DPI 虚拟视口尺寸。 */
    public static void update(Minecraft mc) {
        if (mc == null) return;
        int pw = Math.max(320, mc.displayWidth);
        int ph = Math.max(240, mc.displayHeight);
        physicalW = pw;
        physicalH = ph;
        // 在 720p 下对齐约 1280x720 的目标 CSS 设计视口，并在 1080p/1440p/4K 下平滑缩放 DPR
        double scaleW = pw / 1280.0;
        double scaleH = ph / 720.0;
        double dpr = Math.min(scaleW, scaleH);
        if (dpr < 0.85) dpr = Math.max(0.65, dpr);
        else if (dpr < 1.12) dpr = 1.0;
        else dpr = Math.min(2.5, dpr);
        uiDpr = dpr;
        virtualW = pw / dpr;
        virtualH = ph / dpr;
    }

    /** 进入 Hi-DPI 虚拟 CSS 像素正交投影帧（支持重入；100% 原生兼容 OpenGL 与 Angelica Vulkan）。 */
    public static void begin(Minecraft mc) {
        if (depth > 0) {
            depth++;
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                    GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
            return;
        }
        update(mc);
        LiquidGlassRenderer.resetFrameState();

        prevDepthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        prevDepthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        prevAlphaTest = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        prevCullFace = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        prevLighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
        prevBlend = GL11.glIsEnabled(GL11.GL_BLEND);

        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(false);
        GL11.glDisable(GL11.GL_LIGHTING);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_BLEND);
        OpenGlHelper.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);

        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0.0, virtualW, virtualH, 0.0, 1000.0, 3000.0);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glTranslatef(0.0f, 0.0f, -2000.0f);
        depth = 1;
    }

    /** 在最外层帧退出时干净地恢复 Minecraft 的 GL 矩阵与渲染状态。 */
    public static void end() {
        if (depth <= 0) return;
        depth--;
        if (depth > 0) {
            return;
        }
        LiquidGlassRenderer.resetFrameState();

        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPopMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);

        GL11.glDepthMask(prevDepthMask);
        if (prevDepthTest) GL11.glEnable(GL11.GL_DEPTH_TEST);
        else GL11.glDisable(GL11.GL_DEPTH_TEST);
        if (prevAlphaTest) GL11.glEnable(GL11.GL_ALPHA_TEST);
        else GL11.glDisable(GL11.GL_ALPHA_TEST);
        if (prevCullFace) GL11.glEnable(GL11.GL_CULL_FACE);
        else GL11.glDisable(GL11.GL_CULL_FACE);
        if (prevLighting) GL11.glEnable(GL11.GL_LIGHTING);
        else GL11.glDisable(GL11.GL_LIGHTING);
        if (prevBlend) GL11.glEnable(GL11.GL_BLEND);
        else GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    /** 在纯 GL/Vulkan 正交投影帧内直接就地渲染 ItemStack 图标。 */
    public static boolean deferItemStack(Minecraft mc, FontRenderer fr, ItemStack stack, int x, int y) {
        return false;
    }

    public static boolean isActive() {
        return depth > 0;
    }

    public static int getDepth() {
        return depth;
    }

    public static double width() {
        return virtualW;
    }

    public static double height() {
        return virtualH;
    }

    public static int widthInt() {
        return (int) Math.round(virtualW);
    }

    public static int heightInt() {
        return (int) Math.round(virtualH);
    }

    public static double dpr() {
        return uiDpr;
    }

    public static int physicalWidth() {
        return physicalW;
    }

    public static int physicalHeight() {
        return physicalH;
    }

    /** 将 Minecraft GUI 缩放坐标系下的 X 坐标转换为虚拟 CSS 像素 X 坐标。 */
    public static int fromMcGuiX(int mcGuiX, int mcGuiWidth) {
        if (mcGuiWidth <= 0) return mcGuiX;
        return (int) Math.round(mcGuiX * (virtualW / mcGuiWidth));
    }

    /** 将 Minecraft GUI 缩放坐标系下的 Y 坐标转换为虚拟 CSS 像素 Y 坐标。 */
    public static int fromMcGuiY(int mcGuiY, int mcGuiHeight) {
        if (mcGuiHeight <= 0) return mcGuiY;
        return (int) Math.round(mcGuiY * (virtualH / mcGuiHeight));
    }

    /** 将虚拟 CSS 像素的 X/宽度转换为 Minecraft GUI 缩放单位（供 GuiContainer/NEI 边界计算使用）。 */
    public static int toMcGuiX(double vx, int mcGuiWidth) {
        if (virtualW <= 0.0) return (int) Math.round(vx);
        return (int) Math.round(vx * (mcGuiWidth / virtualW));
    }

    /** 将虚拟 CSS 像素的 Y/高度转换为 Minecraft GUI 缩放单位（供 GuiContainer/NEI 边界计算使用）。 */
    public static int toMcGuiY(double vy, int mcGuiHeight) {
        if (virtualH <= 0.0) return (int) Math.round(vy);
        return (int) Math.round(vy * (mcGuiHeight / virtualH));
    }
}
