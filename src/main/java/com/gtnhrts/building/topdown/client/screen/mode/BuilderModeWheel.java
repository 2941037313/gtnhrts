package com.gtnhrts.building.topdown.client.screen.mode;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.gtnhrts.building.topdown.common.build.BuilderMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.resources.I18n;

/**
 * 长按 Alt 唤出的四向 RTS 鼠标模式轮盘（2x Hi-DPI TRM-UI 矢量风格，自适应深色/浅色主题）。
 */
public final class BuilderModeWheel {
    private static final int OPTION_DISTANCE = 54;
    private static final int OPTION_START_DISTANCE = 20;
    private static final int OPTION_RADIUS = 17;
    private static final int INNER_RADIUS = 16;
    private static final int OUTER_RADIUS = 82;
    private static final int EDGE_PADDING = 106;
    private static final long OPEN_DURATION_MS = 175L;
    private static final float HOVER_SPEED_PER_SECOND = 15.0F;

    private boolean open;
    private int centerX;
    private int centerY;
    private int lastScreenWidth = 427;
    private int lastScreenHeight = 240;
    private long transitionStartedAtMs;
    private long lastRenderAtMs;
    private final float[] hoverProgress = new float[4];

    public boolean isOpen() { return this.open; }

    public void open(double mouseX, double mouseY, int screenWidth, int screenHeight) {
        this.lastScreenWidth = Math.max(1, screenWidth);
        this.lastScreenHeight = Math.max(1, screenHeight);
        this.centerX = clampCenter(mouseX, screenWidth);
        this.centerY = clampCenter(mouseY, screenHeight);
        this.open = true;
        this.transitionStartedAtMs = now();
        this.lastRenderAtMs = this.transitionStartedAtMs;
        for (int i = 0; i < this.hoverProgress.length; i++) this.hoverProgress[i] = 0.0F;
    }

    static int clampCenter(double coordinate, int screenSize) {
        if (screenSize <= EDGE_PADDING * 2) return Math.max(0, screenSize / 2);
        return clamp((int) Math.round(coordinate), EDGE_PADDING, screenSize - EDGE_PADDING);
    }

    public void close() {
        this.open = false;
        for (int i = 0; i < this.hoverProgress.length; i++) this.hoverProgress[i] = 0.0F;
    }

    public BuilderMode hoveredMode(double mouseX, double mouseY) {
        if (!this.open) return null;
        double dx = mouseX - this.centerX;
        double dy = mouseY - this.centerY;
        double radiusSquared = dx * dx + dy * dy;
        if (radiusSquared < INNER_RADIUS * INNER_RADIUS || radiusSquared > OUTER_RADIUS * OUTER_RADIUS) {
            return null;
        }
        // 上方 = INTERACT（放置投影）
        // 左侧 = ROTATE（旋转投影）
        // 右侧 = QUICK_BUILD 开关（为兼容路由器复用 LINK_STORAGE 枚举槽位）
        // 下方 = AUTO_BUILD 开关（为兼容路由器复用 FUNNEL 枚举槽位）
        if (Math.abs(dx) > Math.abs(dy)) return dx > 0.0D ? BuilderMode.LINK_STORAGE : BuilderMode.ROTATE;
        return dy > 0.0D ? BuilderMode.FUNNEL : BuilderMode.INTERACT;
    }

    public void render(LegacyGuiGraphics graphics, FontRenderer font, int mouseX, int mouseY,
            BuilderMode currentMode) {
        if (!this.open) return;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null) return;

        long timestamp = now();
        float progress = animationProgress(timestamp);
        float deltaSeconds = Math.min(0.05F, Math.max(0L, timestamp - this.lastRenderAtMs) / 1000.0F);
        this.lastRenderAtMs = timestamp;
        BuilderMode hovered = hoveredMode(mouseX, mouseY);
        updateHoverAnimations(hovered, deltaSeconds);

        float alpha = clamp(progress, 0.0F, 1.0F);
        float distance = lerp(progress, OPTION_START_DISTANCE, OPTION_DISTANCE);
        float ringRadius = lerp(progress, 18.0F, 43.0F);

        int mcW = Math.max(1, mc.currentScreen != null ? mc.currentScreen.width : this.lastScreenWidth);
        int mcH = Math.max(1, mc.currentScreen != null ? mc.currentScreen.height : this.lastScreenHeight);

        UiScaleFrame.begin(mc);
        try {
            double vw = UiScaleFrame.width();
            double vh = UiScaleFrame.height();
            double sx = vw / (double) mcW;
            double sy = vh / (double) mcH;
            double scale = (sx + sy) * 0.5;

            double vcx = this.centerX * sx;
            double vcy = this.centerY * sy;
            double vDist = distance * scale;
            double vRingR = ringRadius * scale;
            double baseNodeR = Math.max(24.0, Math.min(34.0, OPTION_RADIUS * scale * 1.10));

            RtsTheme.Palette pal = CommanderSkin.palette();
            boolean autoBuildOn = ProjectionManager.get().isAutoBuildEnabled();

            LiquidGlassRenderer.pushAlpha(alpha);
            try {
                WheelChrome.track(vcx, vcy, vDist, baseNodeR, progress, 4, index(currentMode), index(hovered), pal);
                drawOption(BuilderMode.INTERACT, 0, -1, 0, vcx, vcy, vDist, baseNodeR,
                        currentMode, hovered, progress, pal, autoBuildOn);
                drawOption(BuilderMode.LINK_STORAGE, 1, 0, 1, vcx, vcy, vDist, baseNodeR,
                        currentMode, hovered, progress, pal, autoBuildOn);
                drawOption(BuilderMode.FUNNEL, 0, 1, 2, vcx, vcy, vDist, baseNodeR,
                        currentMode, hovered, progress, pal, autoBuildOn);
                drawOption(BuilderMode.ROTATE, -1, 0, 3, vcx, vcy, vDist, baseNodeR,
                        currentMode, hovered, progress, pal, autoBuildOn);

                // 4. 统一 TRM-UI 状态与提示胶囊（靠近底部停靠栏时自动翻转到轮盘上方！）
                BuilderMode shownMode = hovered == null ? currentMode : hovered;
                String title = modeTitle(shownMode);
                String hint = RtsI18n.zhEn("松开 Alt 或左键确认 · 右键取消",
                        "Release Alt or L-Click confirm · R-Click cancel");
                WheelChrome.caption(vcx, vcy, vDist, baseNodeR * 1.12, vw, vh, title, hint, pal);
            } finally {
                LiquidGlassRenderer.popAlpha();
            }
        } finally {
            UiScaleFrame.end();
        }
    }

    private void drawOption(BuilderMode mode, int dx, int dy, int optionIndex,
            double vcx, double vcy, double vDist, double baseNodeR,
            BuilderMode currentMode, BuilderMode hoveredMode, float openingProgress,
            RtsTheme.Palette pal, boolean autoBuildOn) {
        double cx = vcx + dx * vDist;
        double cy = vcy + dy * vDist;
        boolean current = mode == currentMode;
        boolean hovered = mode == hoveredMode;
        float hover = this.hoverProgress[optionIndex];
        double nodeScale = (0.76 + openingProgress * 0.24) * (1.0 + hover * 0.11);
        double r = baseNodeR * nodeScale;

        WheelChrome.node(cx, cy, r, current, hovered, hover, pal);
        int fgCol = hovered ? pal.onAccent() : current ? pal.trmAccentText() : pal.ink;
        int subCol = hovered ? RtsTheme.withAlpha(pal.onAccent(), .90f) : current ? pal.trmAccentText() : pal.muted;
        double icoSz = Math.max(15.0, Math.min(20.0, r * 0.62));
        RtsIcons.draw(modeIcon(mode), cx, cy - r * 0.18, icoSz, fgCol);

        RtsTrueTypeFont fTag = RtsTrueTypeFont.bold(r >= 28.0 ? 10.0f : 9.0f);
        String shortTag = modeShortTag(mode, autoBuildOn);
        fTag.drawCentered(shortTag, cx, cy + r * 0.22, subCol);

        // 自动建造开关节点上的实时状态指示圆点
        if (mode == BuilderMode.FUNNEL) {
            int stCol = autoBuildOn ? pal.trmOk() : pal.trmWarn();
            if (hovered) stCol = pal.onAccent();
            LiquidGlassRenderer.drawRoundedRect(cx + r * 0.44 - 3.0, cy - r * 0.56 - 3.0, 6.0, 6.0, 3.0, stCol);
        }
    }

    private static int index(BuilderMode mode) {
        if (mode == null) return -1;
        return switch (mode) {
            case INTERACT -> 0;
            case LINK_STORAGE -> 1;
            case FUNNEL -> 2;
            case ROTATE -> 3;
            default -> -1;
        };
    }

    private void updateHoverAnimations(BuilderMode hoveredMode, float deltaSeconds) {
        float amount = clamp(deltaSeconds * HOVER_SPEED_PER_SECOND, 0.0F, 1.0F);
        BuilderMode[] modes = {BuilderMode.INTERACT, BuilderMode.LINK_STORAGE,
                BuilderMode.FUNNEL, BuilderMode.ROTATE};
        for (int i = 0; i < modes.length; i++) {
            this.hoverProgress[i] = lerp(amount, this.hoverProgress[i], modes[i] == hoveredMode ? 1.0F : 0.0F);
        }
    }

    private float animationProgress(long timestamp) {
        float raw = clamp((timestamp - this.transitionStartedAtMs) / (float) OPEN_DURATION_MS, 0.0F, 1.0F);
        float remaining = 1.0F - raw;
        return 1.0F - remaining * remaining * remaining;
    }

    private static RtsIcons.Icon modeIcon(BuilderMode mode) {
        if (mode == BuilderMode.LINK_STORAGE) return RtsIcons.Icon.MODE_LINK;
        if (mode == BuilderMode.FUNNEL) return RtsIcons.Icon.MODE_FUNNEL;
        if (mode == BuilderMode.ROTATE) return RtsIcons.Icon.ROTATE;
        return RtsIcons.Icon.MODE_INTERACT;
    }

    private static String modeShortTag(BuilderMode mode, boolean autoBuildOn) {
        if (mode == BuilderMode.LINK_STORAGE) return RtsI18n.zhEn("框选", "Box");
        if (mode == BuilderMode.FUNNEL) return autoBuildOn ? RtsI18n.zhEn("自建开", "Auto ON") : RtsI18n.zhEn("自建停", "Auto OFF");
        if (mode == BuilderMode.ROTATE) return RtsI18n.zhEn("旋转", "Rotate");
        return RtsI18n.zhEn("放置", "Place");
    }

    private static String modeTitle(BuilderMode mode) {
        String key = modeTranslationKey(mode);
        if (mode == BuilderMode.LINK_STORAGE) {
            return RtsI18n.tr(key, RtsI18n.zhEn("框选区域铺设", "Box Area Build"));
        }
        if (mode == BuilderMode.FUNNEL) {
            return ProjectionManager.get().isAutoBuildEnabled()
                    ? RtsI18n.tr(key, RtsI18n.zhEn("暂停自动建造", "Pause Auto-Build"))
                    : RtsI18n.tr(key, RtsI18n.zhEn("开启自动建造", "Resume Auto-Build"));
        }
        if (mode == BuilderMode.ROTATE) {
            return RtsI18n.tr(key, RtsI18n.zhEn("旋转幽灵投影", "Rotate Projections"));
        }
        return RtsI18n.tr(key, RtsI18n.zhEn("放置幽灵投影", "Place Projections"));
    }

    private static String modeTranslationKey(BuilderMode mode) {
        if (mode == BuilderMode.LINK_STORAGE) return "gtnhrts.wheel.quick_build";
        if (mode == BuilderMode.FUNNEL) {
            return ProjectionManager.get().isAutoBuildEnabled()
                    ? "gtnhrts.wheel.auto_pause"
                    : "gtnhrts.wheel.auto_resume";
        }
        if (mode == BuilderMode.ROTATE) return "gtnhrts.wheel.rotate_proj";
        return "gtnhrts.wheel.place_proj";
    }

    private static String tr(String key) { return I18n.format(key); }
    private static long now() { return System.currentTimeMillis(); }
    private static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
    private static float clamp(float value, float min, float max) { return Math.max(min, Math.min(max, value)); }
    private static float lerp(float amount, float from, float to) { return from + (to - from) * amount; }
}
