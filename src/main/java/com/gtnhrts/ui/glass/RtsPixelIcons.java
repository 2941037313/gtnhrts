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
import org.lwjgl.opengl.GL12;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.Map;

/**
 * 像素入口与功能图标按当前风格选择图集，资源不可用时保留独立图标。
 *
 * <p>每个槽位固定映射到 {@code assets/gtnhrts/textures/gui/pixel_icons/<fileName>.png}，
 * 支持 16×16 / 32×32 透明底 PNG，使用 {@code GL_NEAREST} 最近邻采样确保高分屏下像素边缘锐利不发虚。
 * 玩家或画师既可以直接替换源码/JAR 中的 PNG，也可以通过资源包放入同名路径并按 {@code F3+T} 热重载预览。</p>
 */
public final class RtsPixelIcons {

    public static final String TEXTURE_ROOT = "textures/gui/pixel_icons/";

    public enum PixelIcon {
        // 顶部核心标签页（5）
        NAV_HOME("nav_home", RtsIcons.Icon.HOME),
        NAV_CRAFTING("nav_crafting", RtsIcons.Icon.CRAFTING),
        NAV_STORAGE("nav_storage", RtsIcons.Icon.STORAGE),
        NAV_LINES("nav_lines", RtsIcons.Icon.LINES),
        NAV_BLUEPRINTS("nav_blueprints", RtsIcons.Icon.BLUEPRINTS),

        // 工具入口
        NAV_SPECIAL("nav_special", RtsIcons.Icon.SPECIAL_LEAF),
        NAV_ORESIM("nav_oresim", RtsIcons.Icon.ORESIM),
        NAV_TINKERS("nav_tinkers", RtsIcons.Icon.TINKERS),
        NAV_WORLD("nav_world", RtsIcons.Icon.WORLD),
        NAV_AI("nav_ai", RtsIcons.Icon.AI_SPARK),

        // 左侧下方窗口控制耳栏（6）
        CTRL_NEI_DOCK("ctrl_nei_dock", RtsIcons.Icon.DOCK),
        CTRL_BUILDER_3D("ctrl_builder_3d", RtsIcons.Icon.CUBE_3D),
        CTRL_ISLAND("ctrl_island", RtsIcons.Icon.ISLAND_DOT),
        CTRL_THEME_DARK("ctrl_theme_dark", RtsIcons.Icon.MOON),
        CTRL_THEME_LIGHT("ctrl_theme_light", RtsIcons.Icon.SUN),
        CTRL_SETTINGS("ctrl_settings", RtsIcons.Icon.SETTINGS),

        // 顶栏导航与搜索（3）
        HDR_BACK("hdr_back", RtsIcons.Icon.CHEVRON_LEFT),
        HDR_FORWARD("hdr_forward", RtsIcons.Icon.CHEVRON_RIGHT),
        HDR_SEARCH("hdr_search", RtsIcons.Icon.SEARCH),

        // 底部执行坞栏与状态核（7）
        ACT_RESUME("act_resume", RtsIcons.Icon.RESUME),
        ACT_PLAY("act_play", RtsIcons.Icon.PLAY),
        ACT_PAUSE("act_pause", RtsIcons.Icon.PAUSE),
        ACT_STOP("act_stop", RtsIcons.Icon.STOP),
        ACT_AUTOBUILD("act_autobuild", RtsIcons.Icon.BOLT),
        ACT_QUEUE("act_queue", RtsIcons.Icon.LIST),
        STATUS_CORE("status_core", RtsIcons.Icon.ISLAND_DOT),

        NEI_ORDER("nei_order", RtsIcons.Icon.CRAFTING),
        NEI_SELECT("nei_select", RtsIcons.Icon.CHECK),
        EMPTY_QUEUE("empty_queue", RtsIcons.Icon.LIST),
        EMPTY_PATTERNS("empty_patterns", RtsIcons.Icon.BLUEPRINTS),
        EMPTY_SEARCH("empty_search", RtsIcons.Icon.SEARCH),
        EMPTY_LINES("empty_lines", RtsIcons.Icon.LINES);

        public final String fileName;
        public final RtsIcons.Icon fallback;

        PixelIcon(String fileName, RtsIcons.Icon fallback) {
            this.fileName = fileName;
            this.fallback = fallback;
        }

        public String assetPath() {
            return "assets/gtnhrts/" + TEXTURE_ROOT + fileName + ".png";
        }
    }

    private static final int MISSING = -1;
    private static final Map<PixelIcon, Integer> GL_TEXTURES = new EnumMap<>(PixelIcon.class);
    private static boolean reloadListenerRegistered;

    private RtsPixelIcons() {}

    /** 以完整彩色像素绘制（默认使用 0xFFFFFFFF 原色，不破坏画师像素配色）。 */
    public static void draw(PixelIcon icon, double cx, double cy, double size) {
        draw(icon, cx, cy, size, 0xFFFFFFFF);
    }

    /** 以指定 ARGB 染色/透明度绘制锐利像素图标（使用 GL_NEAREST 采样）。 */
    public static void draw(PixelIcon icon, double cx, double cy, double size, int argbTint) {
        draw(icon, cx, cy, size, size, argbTint);
    }

    public static void draw(PixelIcon icon, double cx, double cy, double width, double height, int argbTint) {
        if (icon == null || Math.min(width, height) <= 1.0 || LiquidGlassRenderer.currentAlpha() <= 0.004f) return;
        if (RtsTheme.isStoneborn()) {
            ForgeIcons.draw(icon, cx, cy, width, height, argbTint);
            return;
        }
        if (CozyIcons.draw(CozyIcons.sprite(icon), cx, cy, Math.min(width, height), argbTint, 0)) return;
        int col = LiquidGlassRenderer.modulateAlpha(argbTint);
        int alpha = (col >>> 24) & 0xFF;
        if (alpha <= 1) return;

        int texId = resolveTextureId(icon);
        if (texId <= 0) {
            RtsIcons.draw(icon.fallback, cx, cy, Math.min(width, height), argbTint);
            return;
        }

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

        double x0 = cx - width / 2;
        double y0 = cy - height / 2;
        double x1 = x0 + width;
        double y1 = y0 + height;

        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.addVertexWithUV(x0, y1, 0.0, 0.0, 1.0);
        t.addVertexWithUV(x1, y1, 0.0, 1.0, 1.0);
        t.addVertexWithUV(x1, y0, 0.0, 1.0, 0.0);
        t.addVertexWithUV(x0, y0, 0.0, 0.0, 0.0);
        t.draw();

        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    /** 清空已上传的像素贴图缓存（供 F3+T 资源包热重载调用）。 */
    public static void clearCache() {
        for (Integer id : GL_TEXTURES.values()) {
            if (id != null && id > 0) {
                try {
                    TextureUtil.deleteTexture(id);
                } catch (Throwable ignored) {}
            }
        }
        GL_TEXTURES.clear();
    }

    private static void ensureReloadListener() {
        if (reloadListenerRegistered) return;
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.getResourceManager() instanceof IReloadableResourceManager) {
                reloadListenerRegistered = true;
                ((IReloadableResourceManager) mc.getResourceManager()).registerReloadListener(
                        (IResourceManager mgr) -> clearCache());
            }
        } catch (Throwable ignored) {}
    }

    private static int resolveTextureId(PixelIcon icon) {
        ensureReloadListener();
        Integer cached = GL_TEXTURES.get(icon);
        if (cached != null) {
            return cached;
        }
        BufferedImage img = loadImage(icon);
        if (img == null) {
            GL_TEXTURES.put(icon, MISSING);
            return MISSING;
        }
        try {
            int texId = TextureUtil.glGenTextures();
            TextureUtil.uploadTextureImageAllocate(texId, img, false, false);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL_TEXTURES.put(icon, texId);
            return texId;
        } catch (Throwable ignored) {
            GL_TEXTURES.put(icon, MISSING);
            return MISSING;
        }
    }

    private static BufferedImage loadImage(PixelIcon icon) {
        String rel = TEXTURE_ROOT + icon.fileName + ".png";
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null && mc.getResourceManager() != null) {
                IResource res = mc.getResourceManager().getResource(new ResourceLocation("gtnhrts", rel));
                if (res != null) {
                    try (InputStream in = res.getInputStream()) {
                        if (in != null) return ImageIO.read(in);
                    }
                }
            }
        } catch (Throwable ignored) {}
        try (InputStream in = RtsPixelIcons.class.getResourceAsStream("/assets/gtnhrts/" + rel)) {
            if (in != null) return ImageIO.read(in);
        } catch (Throwable ignored) {}
        return null;
    }
}
