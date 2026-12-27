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
 * 工具徽章与空状态插图按当前风格选择图集，资源不可用时保留独立徽章。
 *
 * <p>备用徽章规格：
 * <ul>
 *   <li>32×32 工具/标题徽章与 48×32 空状态插图，限定 16 色色板，{@code GL_NEAREST} 最近邻采样；</li>
 *   <li>坐标对齐整数像素；仅允许整数倍缩放（32/64 或 48/96），放不下整数倍时自动回退到对应线性图标；</li>
 *   <li>缺图时静默回退到 {@link RtsIcons}，不刷错误日志，支持 {@code F3+T} 热重载清空缓存。</li>
 * </ul></p>
 */
public final class RtsBadges {

    public static final String TEXTURE_ROOT = "textures/gui/badge/";

    public enum Badge {
        TOOL_WORLD("tool_world", 32, 32, RtsIcons.Icon.WORLD),
        TOOL_BLUEPRINTS("tool_blueprints", 32, 32, RtsIcons.Icon.BLUEPRINTS),
        TOOL_ORESIM("tool_oresim", 32, 32, RtsIcons.Icon.ORESIM),
        TOOL_SPECIAL("tool_special", 32, 32, RtsIcons.Icon.SPECIAL_LEAF),
        TOOL_TINKERS("tool_tinkers", 32, 32, RtsIcons.Icon.TINKERS),
        TOOL_AI("tool_ai", 32, 32, RtsIcons.Icon.AI_SPARK),
        HOME_EMPTY_QUEUE("home_empty_queue", 48, 32, RtsIcons.Icon.LIST),
        EMPTY_SEARCH("empty_search", 48, 32, RtsIcons.Icon.SEARCH),
        EMPTY_PATTERNS("empty_patterns", 48, 32, RtsIcons.Icon.PATTERN),
        EMPTY_LINES("empty_lines", 48, 32, RtsIcons.Icon.LINES),
        SETTINGS_HEADER("settings_header", 32, 32, RtsIcons.Icon.SETTINGS);

        public final String fileName;
        public final int nativeWidth;
        public final int nativeHeight;
        public final RtsIcons.Icon fallback;

        Badge(String fileName, int nativeWidth, int nativeHeight, RtsIcons.Icon fallback) {
            this.fileName = fileName;
            this.nativeWidth = nativeWidth;
            this.nativeHeight = nativeHeight;
            this.fallback = fallback;
        }

        public String assetPath() {
            return "assets/gtnhrts/" + TEXTURE_ROOT + fileName + ".png";
        }
    }

    private static final int MISSING = -1;
    private static final Map<Badge, Integer> GL_TEXTURES = new EnumMap<>(Badge.class);
    private static boolean reloadListenerRegistered;

    private RtsBadges() {}

    /**
     * 在给定最大框 {@code (maxW, maxH)} 内按最大整数倍缩放绘制像素徽章（1× 或 2×）。
     * 放不下 1× 整数倍或缺图时，自动回退为对应的线性图标（按 {@code fallbackTint} 着色）。
     */
    public static void drawFit(Badge badge, double cx, double cy, double maxW, double maxH, int fallbackTint) {
        drawFit(badge, cx, cy, maxW, maxH, 0xFFFFFFFF, fallbackTint);
    }

    public static void drawFit(Badge badge, double cx, double cy, double maxW, double maxH,
                               int spriteTint, int fallbackTint) {
        if (badge == null || maxW <= 1.0 || maxH <= 1.0 || LiquidGlassRenderer.currentAlpha() <= 0.004f) return;
        if (RtsTheme.isStoneborn()) {
            ForgeIcons.draw(badge, cx, cy, maxW, maxH, spriteTint);
            return;
        }
        var artwork = CozyIcons.sprite(badge);
        int tint = artwork.tint() ? (spriteTint & 0xFF000000) | (fallbackTint & 0x00FFFFFF) : spriteTint;
        if (CozyIcons.draw(artwork, cx, cy, Math.min(maxW, maxH), tint, 0)) return;
        int scale = Math.min((int) Math.floor(maxW / badge.nativeWidth),
                (int) Math.floor(maxH / badge.nativeHeight));
        if (scale < 1) {
            RtsIcons.draw(badge.fallback, cx, cy, Math.min(maxW, maxH) * 0.78, fallbackTint);
            return;
        }
        int clampedScale = Math.min(2, scale);
        int drawW = badge.nativeWidth * clampedScale;
        int drawH = badge.nativeHeight * clampedScale;

        int texId = resolveTextureId(badge);
        if (texId <= 0) {
            RtsIcons.draw(badge.fallback, cx, cy, Math.min(drawW, drawH) * 0.72, fallbackTint);
            return;
        }

        int col = LiquidGlassRenderer.modulateAlpha(spriteTint);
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

        // 严格对齐整数像素坐标，杜绝半像素模糊
        int x0 = (int) Math.round(cx - drawW * 0.5);
        int y0 = (int) Math.round(cy - drawH * 0.5);
        int x1 = x0 + drawW;
        int y1 = y0 + drawH;

        Tessellator t = Tessellator.instance;
        t.startDrawingQuads();
        t.addVertexWithUV(x0, y1, 0.0, 0.0, 1.0);
        t.addVertexWithUV(x1, y1, 0.0, 1.0, 1.0);
        t.addVertexWithUV(x1, y0, 0.0, 1.0, 0.0);
        t.addVertexWithUV(x0, y0, 0.0, 0.0, 0.0);
        t.draw();

        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
    }

    /** 将既有 {@link RtsPixelIcons.PixelIcon} 空状态枚举映射到新版 {@code badge/} 徽章。 */
    public static Badge fromPixelIcon(RtsPixelIcons.PixelIcon icon) {
        if (icon == null) return null;
        return switch (icon) {
            case NAV_WORLD -> Badge.TOOL_WORLD;
            case NAV_BLUEPRINTS -> Badge.TOOL_BLUEPRINTS;
            case NAV_ORESIM -> Badge.TOOL_ORESIM;
            case NAV_SPECIAL -> Badge.TOOL_SPECIAL;
            case NAV_TINKERS -> Badge.TOOL_TINKERS;
            case NAV_AI -> Badge.TOOL_AI;
            case EMPTY_QUEUE -> Badge.HOME_EMPTY_QUEUE;
            case EMPTY_SEARCH -> Badge.EMPTY_SEARCH;
            case EMPTY_PATTERNS -> Badge.EMPTY_PATTERNS;
            case EMPTY_LINES -> Badge.EMPTY_LINES;
            default -> null;
        };
    }

    public static void clearCache() {
        for (Integer id : GL_TEXTURES.values()) {
            if (id != null && id > 0) {
                try { TextureUtil.deleteTexture(id); } catch (Throwable ignored) {}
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

    private static int resolveTextureId(Badge badge) {
        ensureReloadListener();
        Integer cached = GL_TEXTURES.get(badge);
        if (cached != null) return cached;
        BufferedImage img = loadImage(badge);
        if (img == null) {
            GL_TEXTURES.put(badge, MISSING);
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
            GL_TEXTURES.put(badge, texId);
            return texId;
        } catch (Throwable ignored) {
            GL_TEXTURES.put(badge, MISSING);
            return MISSING;
        }
    }

    private static BufferedImage loadImage(Badge badge) {
        String rel = TEXTURE_ROOT + badge.fileName + ".png";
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
        try (InputStream in = RtsBadges.class.getResourceAsStream("/assets/gtnhrts/" + rel)) {
            if (in != null) return ImageIO.read(in);
        } catch (Throwable ignored) {}
        return null;
    }
}
