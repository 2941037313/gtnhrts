package com.gtnhrts.ui.glass;

/** 工具、空状态和设置徽章与普通动作共用图集及资源重载监听器。 */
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

    private RtsBadges() {}

    public static void drawFit(Badge badge, double cx, double cy, double maxW, double maxH, int fallbackTint) {
        drawFit(badge, cx, cy, maxW, maxH, 0xFFFFFFFF, fallbackTint);
    }

    public static void drawFit(Badge badge, double cx, double cy, double maxW, double maxH,
                               int spriteTint, int fallbackTint) {
        if (badge == null || maxW <= 1.0 || maxH <= 1.0 || LiquidGlassRenderer.currentAlpha() <= 0.004f) return;
        int alpha = ((spriteTint >>> 24) * (fallbackTint >>> 24) + 127) / 255;
        RtsIcons.draw(badge.fallback, cx, cy, Math.min(maxW, maxH), (fallbackTint & 0xFFFFFF) | (alpha << 24));
    }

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

    public static void clearCache() { RtsIcons.clearCache(); }
}
