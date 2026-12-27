package com.gtnhrts.ui.glass;

/** 兼容旧像素图标入口。实际绘制统一使用当前主题的动作或徽章。 */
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

    private RtsPixelIcons() {}

    public static void draw(PixelIcon icon, double cx, double cy, double size) {
        draw(icon, cx, cy, size, 0xFFFFFFFF);
    }

    /** 保留像素图标调用入口，实际按控件尺寸绘制对应线稿。 */
    public static void draw(PixelIcon icon, double cx, double cy, double size, int argbTint) {
        draw(icon, cx, cy, size, size, argbTint);
    }

    public static void draw(PixelIcon icon, double cx, double cy, double width, double height, int argbTint) {
        if (icon == null || Math.min(width, height) <= 1.0 || LiquidGlassRenderer.currentAlpha() <= 0.004f) return;
        int ink = argbTint == 0xFFFFFFFF ? CommanderSkin.palette().ink : argbTint;
        RtsIcons.draw(ForgeIcons.action(icon), cx, cy, Math.min(width, height), ink);
    }

    public static void clearCache() { RtsIcons.clearCache(); }
}
