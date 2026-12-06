package com.rtsbuilding.rtsbuilding.client.screen.mode;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.nei.NeiBridge;
import com.gtnhrts.projection.ProjectionManager;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.theme.RtsTheme;
import com.rtsbuilding.rtsbuilding.client.input.overlay.LegacyGuiGraphics;
import com.rtsbuilding.rtsbuilding.common.build.BuilderMode;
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
        // Top = INTERACT (Place Projections)
        // Left = ROTATE (Rotate Projections)
        // Right = QUICK_BUILD toggle (represented via LINK_STORAGE enum slot for router compatibility)
        // Bottom = AUTO_BUILD toggle (represented via FUNNEL enum slot for router compatibility)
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

            RtsTheme.Palette pal = RtsTheme.resolvedPalette();
            boolean autoBuildOn = ProjectionManager.get().isAutoBuildEnabled();

            LiquidGlassRenderer.pushAlpha(alpha);
            try {
                // 1. Anti-aliased frosted TRM-UI radial track ring + hairline rim
                int trackCol = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.62f : 0.78f);
                int rimCol = RtsTheme.withAlpha(pal.trmLine(), pal.dark ? 0.85f : 0.90f);
                double trackThick = Math.max(8.0, 10.0 * (scale / 2.0));
                double ringDia = Math.max(28.0, vRingR * 2.0 + trackThick);
                LiquidGlassRenderer.drawDonutRing(vcx - ringDia * 0.5, vcy - ringDia * 0.5, ringDia, trackThick, trackCol, null, null);
                LiquidGlassRenderer.drawDonutRing(vcx - (ringDia + 1.5) * 0.5, vcy - (ringDia + 1.5) * 0.5, ringDia + 1.5, 1.3, rimCol, null, null);

                // 2. Center TRM-UI hub disc + directional pointer indicator
                double hubR = 13.0 + progress * 3.0;
                int hubBg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.94f : 0.98f);
                int hubEdge = hovered != null ? RtsTheme.withAlpha(pal.accent, 0.75f) : pal.trmHairline();
                LiquidGlassRenderer.drawSdfPanel(vcx - hubR, vcy - hubR, hubR * 2.0, hubR * 2.0, hubR,
                        hubBg, hubBg, hubEdge, hovered != null ? 1.4f : 1.0f,
                        pal.dark ? 0.42f : 0.14f, 12.0f, 3.0f, 0f, -1f);

                double dotR = 3.5;
                int dotCol = hovered != null ? pal.accent : pal.muted;
                LiquidGlassRenderer.drawRoundedRect(vcx - dotR, vcy - dotR, dotR * 2.0, dotR * 2.0, dotR, dotCol);
                if (hovered != null) {
                    int hdx = hovered == BuilderMode.LINK_STORAGE ? 1 : (hovered == BuilderMode.ROTATE ? -1 : 0);
                    int hdy = hovered == BuilderMode.FUNNEL ? 1 : (hovered == BuilderMode.INTERACT ? -1 : 0);
                    double px = vcx + hdx * (hubR - 4.5);
                    double py = vcy + hdy * (hubR - 4.5);
                    LiquidGlassRenderer.drawRoundedRect(px - 2.5, py - 2.5, 5.0, 5.0, 2.5, pal.accent);
                }

                // 3. Four Hi-DPI circular TRM-UI option nodes
                drawOption(BuilderMode.INTERACT, 0, -1, 0, vcx, vcy, vDist, baseNodeR,
                        currentMode, hovered, progress, pal, autoBuildOn);
                drawOption(BuilderMode.LINK_STORAGE, 1, 0, 1, vcx, vcy, vDist, baseNodeR,
                        currentMode, hovered, progress, pal, autoBuildOn);
                drawOption(BuilderMode.FUNNEL, 0, 1, 2, vcx, vcy, vDist, baseNodeR,
                        currentMode, hovered, progress, pal, autoBuildOn);
                drawOption(BuilderMode.ROTATE, -1, 0, 3, vcx, vcy, vDist, baseNodeR,
                        currentMode, hovered, progress, pal, autoBuildOn);

                // 4. Unified TRM-UI Status + Hint Pill (auto-flips above wheel if near bottom dock!)
                BuilderMode shownMode = hovered == null ? currentMode : hovered;
                String title = modeTitle(shownMode);
                String hint = RtsI18n.zhEn("松开 Alt 或左键确认 · 右键取消",
                        "Release Alt or L-Click confirm · R-Click cancel");
                drawUnifiedInfoPill(vcx, vcy, vDist, baseNodeR * 1.12, vw, vh, title, hint, pal);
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

        // Soft accent outer glow ring when hovered
        if (hover > 0.04f) {
            double glowR = r + 4.0 * hover;
            int glowCol = RtsTheme.withAlpha(pal.accent, 0.24f * hover);
            LiquidGlassRenderer.drawRoundedRect(cx - glowR, cy - glowR, glowR * 2.0, glowR * 2.0, glowR, glowCol);
        }

        int bgCol, borderCol, fgCol, subCol;
        float strokeW;
        if (hovered) {
            bgCol = pal.accent;
            borderCol = pal.accent;
            fgCol = pal.onAccent();
            subCol = RtsTheme.withAlpha(pal.onAccent(), 0.90f);
            strokeW = 1.5f;
        } else if (current) {
            bgCol = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.96f : 0.99f);
            borderCol = pal.accent;
            fgCol = pal.trmAccentText();
            subCol = pal.trmAccentText();
            strokeW = 1.8f;
        } else {
            bgCol = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.94f : 0.98f);
            borderCol = pal.trmLine();
            fgCol = pal.ink;
            subCol = pal.muted;
            strokeW = 1.0f;
        }

        LiquidGlassRenderer.drawSdfPanel(cx - r, cy - r, r * 2.0, r * 2.0, r,
                bgCol, bgCol, borderCol, strokeW,
                pal.dark ? 0.48f : 0.16f, 16.0f, 5.0f, 0f, -1f);
        if (current && !hovered) {
            double innerR = Math.max(4.0, r - 2.0);
            LiquidGlassRenderer.drawRoundedRect(cx - innerR, cy - innerR, innerR * 2.0, innerR * 2.0, innerR, pal.trmAccentSoft());
        }

        // Crisp 2x Hi-DPI vector icon + short Chinese caption inside the circular node
        double icoSz = Math.max(15.0, Math.min(20.0, r * 0.62));
        RtsIcons.draw(modeIcon(mode), cx, cy - r * 0.18, icoSz, fgCol);

        RtsTrueTypeFont fTag = RtsTrueTypeFont.bold(r >= 28.0 ? 10.0f : 9.0f);
        String shortTag = modeShortTag(mode, autoBuildOn);
        fTag.drawCentered(shortTag, cx, cy + r * 0.22, subCol);

        // Live status indicator dot on Auto-Build toggle node
        if (mode == BuilderMode.FUNNEL) {
            int stCol = autoBuildOn ? pal.trmOk() : pal.trmWarn();
            if (hovered) stCol = pal.onAccent();
            LiquidGlassRenderer.drawRoundedRect(cx + r * 0.44 - 3.0, cy - r * 0.56 - 3.0, 6.0, 6.0, 3.0, stCol);
        }
    }

    private static void drawUnifiedInfoPill(double vcx, double vcy, double vDist, double maxNodeR,
            double vw, double vh, String title, String hint, RtsTheme.Palette pal) {
        RtsTrueTypeFont fTit = RtsTrueTypeFont.bold(12.5f);
        RtsTrueTypeFont fHint = RtsTrueTypeFont.regular(10.5f);
        double titW = fTit.width(title);
        double hintW = fHint.width(hint);
        double pillW = Math.max(168.0, Math.min(vw - 32.0, Math.max(titW, hintW) + 34.0));
        double pillH = 40.0;

        boolean neiOn = RtsConfig.uiShowNeiSidebars && NeiBridge.isNeiVisible();
        double bottomHudTop = vh - (neiOn ? 52.0 : 24.0) - 122.0;
        double belowY = vcy + vDist + maxNodeR + 12.0;
        double py = (belowY + pillH <= bottomHudTop)
                ? belowY
                : Math.max(54.0, vcy - vDist - maxNodeR - 12.0 - pillH);
        double px = Math.max(16.0, Math.min(vw - pillW - 16.0, vcx - pillW * 0.5));

        int bg = RtsTheme.withAlpha(pal.trmSurface(), pal.dark ? 0.96f : 0.99f);
        LiquidGlassRenderer.drawSdfPanel(px, py, pillW, pillH, 12.0, bg, bg, pal.trmHairline(), 1.0f,
                pal.dark ? 0.50f : 0.18f, 18.0f, 6.0f, 0f, -1f);
        LiquidGlassRenderer.drawRoundedRect(px + 8.0, py + 9.0, 3.0, pillH - 18.0, 1.5, pal.accent);

        double textCx = px + pillW * 0.5 + 3.0;
        fTit.drawCentered(title, textCx, py + 5.0, pal.ink);
        fHint.drawCentered(hint, textCx, py + 22.0, pal.muted);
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
        if (mode == BuilderMode.LINK_STORAGE) return RtsIcons.Icon.BLUEPRINTS;
        if (mode == BuilderMode.FUNNEL) return RtsIcons.Icon.BOLT;
        if (mode == BuilderMode.ROTATE) return RtsIcons.Icon.RESUME;
        return RtsIcons.Icon.CUBE_3D;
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
