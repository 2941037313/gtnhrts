package com.gtnhrts.ui.glass;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.item.ItemStack;
import org.lwjgl.opengl.GL11;

/**
 * Pure native Minecraft/OpenGL + Angelica Vulkan ({@code SDL_GPU}) Hi-DPI CSS-pixel coordinate frame.
 *
 * <p>Uses strictly standard {@code GL11} matrix/blend state redirected cleanly through Angelica's
 * {@code GLStateManager} / {@code GLSM*} pipeline — zero Skija, zero JNI, zero native DLL dependencies.</p>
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

    /** Computes current Hi-DPI virtual viewport from the physical framebuffer dimensions. */
    public static void update(Minecraft mc) {
        if (mc == null) return;
        int pw = Math.max(320, mc.displayWidth);
        int ph = Math.max(240, mc.displayHeight);
        physicalW = pw;
        physicalH = ph;
        // Target CSS design viewport ~1280x720 on 720p, smoothly scaling DPR on 1080p/1440p/4K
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

    /** Enters the Hi-DPI virtual CSS-pixel orthographic frame (re-entrant; 100% OpenGL &amp; Angelica Vulkan native). */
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

    /** Restores Minecraft GL matrices and render state cleanly on outermost frame exit. */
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

    /** Always renders ItemStacks directly in-place inside our pure GL/Vulkan ortho frame. */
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

    /** Converts a Minecraft GUI-scaled X coordinate to virtual CSS pixel X. */
    public static int fromMcGuiX(int mcGuiX, int mcGuiWidth) {
        if (mcGuiWidth <= 0) return mcGuiX;
        return (int) Math.round(mcGuiX * (virtualW / mcGuiWidth));
    }

    /** Converts a Minecraft GUI-scaled Y coordinate to virtual CSS pixel Y. */
    public static int fromMcGuiY(int mcGuiY, int mcGuiHeight) {
        if (mcGuiHeight <= 0) return mcGuiY;
        return (int) Math.round(mcGuiY * (virtualH / mcGuiHeight));
    }

    /** Converts a virtual CSS pixel X/width to Minecraft GUI-scaled units (for GuiContainer/NEI bounds). */
    public static int toMcGuiX(double vx, int mcGuiWidth) {
        if (virtualW <= 0.0) return (int) Math.round(vx);
        return (int) Math.round(vx * (mcGuiWidth / virtualW));
    }

    /** Converts a virtual CSS pixel Y/height to Minecraft GUI-scaled units (for GuiContainer/NEI bounds). */
    public static int toMcGuiY(double vy, int mcGuiHeight) {
        if (virtualH <= 0.0) return (int) Math.round(vy);
        return (int) Math.round(vy * (mcGuiHeight / virtualH));
    }
}
