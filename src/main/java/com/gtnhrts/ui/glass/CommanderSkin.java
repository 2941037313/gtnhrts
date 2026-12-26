package com.gtnhrts.ui.glass;

import com.cleanroommc.modularui.api.ITheme;
import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.ui.glass.LiquidGlassRenderer.LedState;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.ui.theme.RtsTheme.Palette;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import static com.gtnhrts.ui.glass.LiquidGlassRenderer.*;
import static com.gtnhrts.ui.theme.RtsTheme.blendColor;
import static com.gtnhrts.ui.theme.RtsTheme.withAlpha;

/** Shared by ModularUI panels, the world HUD and the builder. Coordinates stay in the caller's frame. */
public final class CommanderSkin {
    private CommanderSkin() {}

    private static ITheme lastTheme;
    private static Palette lastBase, lastPalette;

    // 120ms 取景角收拢动画轻量状态表（仅在开启过渡动画时使用）
    private static final Map<Long, long[]> BRACKET_TIMERS = new HashMap<>(64);
    private static long lastBracketPruneMs = 0L;

    public static String themeId() {
        return RtsTheme.resolvedPalette().dark ? "gtnhrts.dark" : "gtnhrts.light";
    }

    public static Palette palette() {
        return palette(ITheme.get(themeId()));
    }

    /** ModularUI replaces its theme objects on resource reload. Do not keep stale HUD colours. */
    public static Palette palette(ITheme theme) {
        var base = RtsTheme.resolvedPalette();
        if (base != RtsTheme.active().base || theme == null || !theme.getId().startsWith("gtnhrts.")) return base;
        if (lastTheme == theme && lastBase == base) return lastPalette;
        if (lastTheme != null && lastTheme != theme) {
            RtsTheme.NameplateTokens.invalidateCache();
        }
        var panel = theme.getPanelTheme().getTheme();
        var button = theme.getButtonTheme().getTheme();
        var hover = theme.getButtonTheme().getHoverTheme();
        lastPalette = new Palette(panel.getColor(), button.getColor(), hover.getColor(),
                panel.getTextColor(), panel.getIconColor(), button.getIconColor(), hover.getIconColor(),
                theme.getTextFieldTheme().getTheme().getColor(), theme.getToggleButtonTheme().getTheme().getColor(),
                theme.getScrollbarTheme().getTheme().getColor(), base.dark,
                RtsTheme.NameplateTokens.forTheme(base.dark));
        lastBase = base;
        lastTheme = theme;
        return lastPalette;
    }

    /** All dimensions are logical pixels, including when the builder operates at a different zoom. */
    public static final int BUTTON_RADIUS = 5, SLOT_RADIUS = 3, MARK_RADIUS = 2;
    public static final int WINDOW_CUT = 6, DIALOG_CUT = 6, CARD_CUT = 4, BUTTON_CUT = 3, SLOT_CUT = 2, MARK_CUT = 2;
    public static final int TITLE = 15, BODY = 13, NOTE = 11, COUNT = 10;

    public static boolean animationsEnabled() {
        try {
            return Config.isUiAnimationsEnabled();
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---- 基础绘制转发（供外部统一调用） ----

    public static void chamferFillRect(double x, double y, double w, double h, double cut, int corners, int argb) {
        chamferFill(x, y, w, h, cut, corners, argb);
    }

    public static void chamferFrameRect(double x, double y, double w, double h, double cut, int corners,
                                        int outer, int bevelHi, int bevelLo, boolean raised) {
        chamferFrame(x, y, w, h, cut, corners, outer, bevelHi, bevelLo, raised);
    }

    public static void hazardStrip(Palette p, double x, double y, double w, double h) {
        LiquidGlassRenderer.hazardStrip(x, y, w, h, p.hazardA(), p.hazardB(), 0.35f);
    }

    public static void led(Palette p, double x, double y, double size, LedState state) {
        int fill = switch (state) {
            case RUNNING -> p.accent;
            case READY -> p.trmOk();
            case RESTRICTED -> p.trmWarn();
            case FAULT -> p.trmDanger();
            case UNKNOWN -> p.muted;
        };
        LiquidGlassRenderer.led(x, y, size, state, p.frameOuter(), fill, animationsEnabled());
    }

    public static void divider(Palette p, double x, double y, double length, boolean horizontal) {
        if (!p.isChamfer()) {
            drawRoundedRect(x, y, horizontal ? length : 1, horizontal ? 1 : length, 0, p.trmHairline());
            return;
        }
        drawGrooveLine(x, y, length, horizontal, p.frameOuter(), p.bevelLight());
    }

    /** 统一取景角选中框（含可选 120ms 从外侧 2px 收拢动画）。 */
    public static void brackets(Palette p, double x, double y, double w, double h,
                                double cut, int corners, double thickness, double arm) {
        double expand = bracketExpandPx(x, y, w, h);
        double effArm = arm > 0 ? arm : Math.max(3.0, Math.min(6.0, Math.min(w, h) * 0.25));
        double effTh = thickness > 0 ? thickness : (Math.min(w, h) <= 30.0 ? 2.0 : 1.0);
        cornerBrackets(x - expand, y - expand, w + expand * 2.0, h + expand * 2.0,
                effArm, effTh, cut, corners, p.accent);
    }

    private static double bracketExpandPx(double x, double y, double w, double h) {
        if (!animationsEnabled()) return 0.0;
        long now = System.currentTimeMillis();
        long key = (Math.round(x) & 0xFFFFL)
                | ((Math.round(y) & 0xFFFFL) << 16)
                | ((Math.round(w) & 0xFFFFL) << 32)
                | ((Math.round(h) & 0xFFFFL) << 48);
        long[] stamp = BRACKET_TIMERS.get(key);
        if (stamp == null || now - stamp[1] > 140L) {
            stamp = new long[] { now, now };
            BRACKET_TIMERS.put(key, stamp);
        } else {
            stamp[1] = now;
        }
        if (now - lastBracketPruneMs > 5000L) {
            lastBracketPruneMs = now;
            for (Iterator<long[]> it = BRACKET_TIMERS.values().iterator(); it.hasNext(); ) {
                if (now - it.next()[1] > 2000L) it.remove();
            }
        }
        long elapsed = now - stamp[0];
        if (elapsed >= 120L) return 0.0;
        double t = 1.0 - (elapsed / 120.0);
        return 2.0 * t * t;
    }

    // ---- 窗口、弹窗、卡片与浮层 ----

    public static void window(Palette p, double x, double y, double w, double h, double header) {
        windowInternal(p, x, y, w, h, header, true, false);
    }

    public static void dialog(Palette p, double x, double y, double w, double h, double header, boolean danger) {
        windowInternal(p, x, y, w, h, header, false, danger);
    }

    private static void windowInternal(Palette p, double x, double y, double w, double h,
                                       double header, boolean showGrid, boolean dangerTop) {
        if (w < 12 || h < 12) return;
        if (!p.isChamfer()) {
            drawRoundedRect(x, y, w, h, 8, p.bg);
            double bar = Math.min(h - 2, Math.max(0, header));
            if (bar > 4) {
                drawRoundedRect(x, y, w, bar, 8, p.nav);
                drawRoundedRect(x, y + bar / 2, w, bar / 2, 0, p.nav);
                drawRoundedRect(x + 1, y + bar - 1, w - 2, 1, 0, p.border);
            }
            drawRoundedOutline(x, y, w, h, 8, 1, p.border);
            return;
        }
        chamferFill(x, y, w, h, WINDOW_CUT, CORNERS_ALL, p.bg);
        double bar = Math.min(h - 2, Math.max(0, header));
        if (showGrid && p.dark && ((p.gridDot() >>> 24) & 0xFF) > 0) {
            double gx = x + 6, gy = y + Math.max(6, bar + 2);
            double gw = w - 12, gh = h - Math.max(6, bar + 2) - 6;
            if (gw > 16 && gh > 16) drawBlueprintGrid(gx, gy, gw, gh, p.gridDot());
        }
        if (bar > 4) {
            chamferFill(x + 1, y + 1, w - 2, bar - 1, Math.max(0, WINDOW_CUT - 1), CORNER_TL | CORNER_TR, p.plate());
            drawGrooveLine(x + 2, y + bar - 1, w - 4, true, p.frameOuter(), p.bevelLight());
        }
        if (dangerTop) {
            hazardStrip(p, x + WINDOW_CUT, y + 1, Math.max(0, w - WINDOW_CUT * 2), 3);
        }
        chamferFrame(x, y, w, h, WINDOW_CUT, CORNERS_ALL, p.frameOuter(), p.bevelLight(), p.bevelDark(), true);
        drawRivets(x, y, w, h, WINDOW_CUT, p.rivet());
    }

    /** 任务浮窗铭牌：四角切 6、外线+凸斜面；告警时外线改语义色+顶边 2px 警示斜纹。 */
    public static void island(Palette p, double x, double y, double w, double h, double header,
                              int alertColor, boolean alert, boolean glass) {
        if (w < 12 || h < 12) return;
        if (!p.isChamfer()) {
            window(p, x, y, w, h, header);
            return;
        }
        int fill = glass ? withAlpha(p.plate(), p.dark ? 0.86f : 0.90f) : p.bg;
        chamferFill(x, y, w, h, WINDOW_CUT, CORNERS_ALL, fill);
        if (glass) {
            chamferFillGradient(x + 1, y + 1, w - 2, Math.min(18, h * 0.45),
                    Math.max(0, WINDOW_CUT - 1), CORNER_TL | CORNER_TR,
                    withAlpha(0xFFFFFFFF, p.dark ? 0.08f : 0.35f), 0x00FFFFFF);
        }
        double bar = Math.min(h - 2, Math.max(0, header));
        if (bar > 4) {
            chamferFill(x + 1, y + 1, w - 2, bar - 1, Math.max(0, WINDOW_CUT - 1), CORNER_TL | CORNER_TR, p.plate());
            drawGrooveLine(x + 2, y + bar - 1, w - 4, true, p.frameOuter(), p.bevelLight());
        }
        if (alert) {
            hazardStrip(p, x + WINDOW_CUT, y + 1, Math.max(0, w - WINDOW_CUT * 2), 2);
        }
        int outer = alert && alertColor != 0 ? alertColor : p.frameOuter();
        chamferFrame(x, y, w, h, WINDOW_CUT, CORNERS_ALL, outer, p.bevelLight(), p.bevelDark(), true);
    }

    public static void surface(Palette p, double x, double y, double w, double h, boolean accent) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            drawRoundedRect(x, y, w, h, BUTTON_RADIUS,
                    accent ? blendColor(p.surface, p.accent, .12f) : p.surface);
            return;
        }
        int fill = accent ? blendColor(p.plate(), p.accent, .12f) : p.plate();
        chamferFill(x, y, w, h, CARD_CUT, CORNERS_DIAG, fill);
    }

    public static void section(Palette p, double x, double y, double w, double h) {
        if (w < 12 || h < 12) return;
        if (!p.isChamfer()) {
            drawRoundedOutline(x, y, w, h, BUTTON_RADIUS, 1, p.trmHairline());
            return;
        }
        chamferFrame(x, y, w, h, CARD_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), true);
    }

    public static void panel(Palette p, double x, double y, double w, double h) {
        surface(p, x, y, w, h, false);
        section(p, x, y, w, h);
    }

    /** 悬停提示：对角切 2，plate 底 + 外线，不加斜面。 */
    public static void tooltipBox(Palette p, double x, double y, double w, double h) {
        if (w < 4 || h < 4) return;
        if (!p.isChamfer()) {
            panel(p, x, y, w, h);
            return;
        }
        chamferFill(x, y, w, h, SLOT_CUT, CORNERS_DIAG, p.plate());
        chamferOutline(x, y, w, h, SLOT_CUT, CORNERS_DIAG, 1.0, p.frameOuter());
    }

    /** 下拉菜单：对角切 3，外线 + 凸斜面，外扩 1px 阴影（黑 40%）。 */
    public static void dropdownBox(Palette p, double x, double y, double w, double h, double header) {
        if (w < 8 || h < 8) return;
        if (!p.isChamfer()) {
            window(p, x, y, w, h, header);
            return;
        }
        chamferFill(x - 1, y - 1, w + 2, h + 2, BUTTON_CUT + 1, CORNERS_DIAG, 0x66000000);
        chamferFill(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, p.plate());
        double bar = Math.min(h - 2, Math.max(0, header));
        if (bar > 4) {
            drawGrooveLine(x + 2, y + bar - 1, w - 4, true, p.frameOuter(), p.bevelLight());
        }
        chamferFrame(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), true);
    }

    /** 提示条（toast）：对角切 3，凸；左边 3px 竖条用语义色，竖条两端切 45°。 */
    public static void toastBox(Palette p, double x, double y, double w, double h, int toneArgb) {
        if (w < 8 || h < 8) return;
        if (!p.isChamfer()) {
            panel(p, x, y, w, h);
            drawRoundedRect(x + 8, y + 9, 3, Math.max(4, h - 18), 1.5, toneArgb);
            return;
        }
        chamferFill(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, p.plateRaised());
        chamferFrame(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), true);
        drawChamferBar(x + 5, y + 6, 3, Math.max(4, h - 12), false, toneArgb);
    }

    public static int hover(Palette p) {
        return pressed() ? blendColor(p.hover, 0xFF000000, p.dark ? .16f : .08f) : p.hover;
    }

    private static boolean pressed() {
        return org.lwjgl.input.Mouse.isCreated() && org.lwjgl.input.Mouse.isButtonDown(0);
    }

    // ---- 按钮（主 / 次 / 文本 / 危险 / 图标） ----

    public static void primary(Palette p, double x, double y, double w, double h, boolean over) {
        primary(p, x, y, w, h, over, true, false);
    }

    public static void primary(Palette p, double x, double y, double w, double h,
                               boolean over, boolean enabled, boolean focused) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            int fill = !enabled ? p.surface : over ? pressed() ? blendColor(p.accent, p.ink, .12f) : p.accentHover : p.accent;
            drawRoundedRect(x, y, w, h, BUTTON_RADIUS, fill);
            return;
        }
        if (!enabled) {
            chamferFill(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, p.plate());
            chamferOutline(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, 1.0, p.frameOuter());
            return;
        }
        boolean down = over && pressed();
        double dy = down ? 1.0 : 0.0;
        int fill = over ? (down ? blendColor(p.accent, 0xFF000000, .14f) : p.accentHover) : p.accent;
        if (focused) {
            chamferOutline(x - 1, y - 1 + dy, w + 2, h + 2, BUTTON_CUT + 1, CORNERS_DIAG, 1.0, p.accentGlow());
        }
        chamferFill(x, y + dy, w, h, BUTTON_CUT, CORNERS_DIAG, fill);
        int topEdge = withAlpha(0xFFFFFFFF, 0.20f);
        chamferFrame(x, y + dy, w, h, BUTTON_CUT, CORNERS_DIAG, p.frameOuter(), topEdge, p.bevelDark(), !down);
    }

    public static void outline(Palette p, double x, double y, double w, double h, boolean over) {
        outline(p, x, y, w, h, over, true, false);
    }

    public static void outline(Palette p, double x, double y, double w, double h,
                               boolean over, boolean enabled, boolean focused) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            drawRoundedRect(x, y, w, h, BUTTON_RADIUS, over && enabled ? hover(p) : p.surface);
            drawRoundedOutline(x, y, w, h, BUTTON_RADIUS, 1, over && enabled ? p.accent : p.trmLine());
            return;
        }
        boolean down = enabled && over && pressed();
        int fill = !enabled ? p.plate() : (over ? hover(p) : p.plateRaised());
        if (focused && enabled) {
            chamferOutline(x - 1, y - 1, w + 2, h + 2, BUTTON_CUT + 1, CORNERS_DIAG, 1.0, p.accentGlow());
        }
        chamferFill(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, fill);
        if (enabled) {
            chamferFrame(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), !down);
        } else {
            chamferOutline(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, 1.0, p.frameOuter());
        }
    }

    public static void danger(Palette p, double x, double y, double w, double h, boolean over, boolean enabled) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            drawRoundedRect(x, y, w, h, BUTTON_RADIUS, over && enabled ? p.trmDangerFill() : p.trmDangerSoft());
            return;
        }
        boolean down = enabled && over && pressed();
        int fill = !enabled ? p.plate() : (over ? hover(p) : p.plateRaised());
        chamferFill(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, fill);
        int outer = (enabled && over) ? p.trmDanger() : p.frameOuter();
        if (enabled) {
            chamferFrame(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, outer, p.bevelLight(), p.bevelDark(), !down);
            if (down && w > 8 && h > 8) {
                hazardStrip(p, x + 2, y + h - 4, w - BUTTON_CUT - 2, 3);
            }
        } else {
            chamferOutline(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, 1.0, p.frameOuter());
        }
    }

    public static void textButton(Palette p, double x, double y, double w, double h, boolean over, boolean enabled) {
        if (!enabled || !over || w <= 0 || h <= 0) return;
        outline(p, x, y, w, h, true, true, false);
    }

    public static void iconButton(Palette p, double x, double y, double w, double h,
                                  boolean over, boolean open, boolean enabled) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            if (open) tile(p, x, y, w, h, over, true);
            else if (over && enabled) drawRoundedRect(x, y, w, h, BUTTON_RADIUS, hover(p));
            return;
        }
        if (over && enabled) {
            outline(p, x, y, w, h, true, true, false);
        } else if (open) {
            chamferFill(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, p.accentSoft());
        }
        if (open) {
            brackets(p, x, y, w, h, BUTTON_CUT, CORNERS_DIAG, Math.min(w, h) <= 30 ? 2.0 : 1.0, 0);
        }
    }

    public static void selected(Palette p, double x, double y, double w, double h, boolean over, boolean tab) {
        if (w < 4 || h < 4) return;
        if (!p.isChamfer()) {
            drawRoundedRect(x, y, w, h, BUTTON_RADIUS, over ? blendColor(hover(p), p.accent, .14f) : p.trmAccentSoft());
            if (tab) drawRoundedRect(x + 2, y + h - 3, w - 4, 3, 1, p.accent);
            else drawRoundedRect(x, y + 2, 3, h - 4, 1, p.accent);
            return;
        }
        if (tab) {
            // 导航页签：无边框，底部 3px 45° 切角强调条 + accentSoft 渐隐底
            int bot = over ? blendColor(p.accentSoft(), p.accent, .08f) : p.accentSoft();
            chamferFillGradient(x, y, w, h, 0, 0, withAlpha(p.accent, 0.0f), bot);
            drawChamferBar(x + 2, y + h - 3, w - 4, 3, true, p.accent);
        } else {
            // 列表行：无边框，左侧 3px 45° 切角强调条 + accentSoft 底
            int fill = over ? blendColor(hover(p), p.accent, .14f) : p.accentSoft();
            chamferFill(x, y, w, h, 0, 0, fill);
            drawChamferBar(x, y + 2, 3, h - 4, false, p.accent);
        }
    }

    /** 开关：轨道 35×18 对角切 3（凹），滑块 14×14 对角切 2（凸，开启时中间刻 1px 竖线）。 */
    public static void toggle(Palette p, double x, double cy, double position, boolean enabled) {
        if (!p.isChamfer()) {
            int off = blendColor(p.surface, p.ink, .25f);
            int track = blendColor(off, p.accent, (float) position);
            int thumb = position > .5 ? p.onAccent() : p.ink;
            drawRoundedRect(x, cy - 9, 35, 18, 9, enabled ? track : withAlpha(track, .5f));
            drawRoundedRect(x + 2 + 17 * position, cy - 7, 14, 14, 7, enabled ? thumb : p.muted);
            return;
        }
        int track = blendColor(p.well(), p.accent, (float) position);
        chamferFill(x, cy - 9, 35, 18, BUTTON_CUT, CORNERS_DIAG, enabled ? track : withAlpha(track, .5f));
        chamferFrame(x, cy - 9, 35, 18, BUTTON_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), false);

        double tx = x + 2 + 17 * position;
        double ty = cy - 7;
        int thumb = enabled ? (position > .5 ? p.onAccent() : p.plateRaised()) : p.plate();
        chamferFill(tx, ty, 14, 14, SLOT_CUT, CORNERS_DIAG, thumb);
        chamferFrame(tx, ty, 14, 14, SLOT_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), true);
        if (position > 0.5) {
            int groove = enabled ? p.accent : p.muted;
            chamferFill(tx + 6.5, ty + 4, 1.0, 6.0, 0, 0, groove);
        }
    }

    /** 输入框 / 搜索框：对角切 3，外线 + 凹斜面，well 底；焦点外线改强调色 + 1px accentGlow。 */
    public static void inputBox(Palette p, double x, double y, double w, double h, boolean hovered, boolean focused) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            drawRoundedRect(x, y, w, h, 5, focused ? p.accent : p.border);
            drawRoundedRect(x + 1, y + 1, w - 2, h - 2, 4, p.input);
            return;
        }
        if (focused) {
            chamferOutline(x - 1, y - 1, w + 2, h + 2, BUTTON_CUT + 1, CORNERS_DIAG, 1.0, p.accentGlow());
        }
        chamferFill(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, p.well());
        int outer = focused ? p.accent : hovered ? blendColor(p.frameOuter(), p.ink, p.dark ? 0.22f : 0.16f) : p.frameOuter();
        chamferFrame(x, y, w, h, BUTTON_CUT, CORNERS_DIAG, outer, p.bevelLight(), p.bevelDark(), false);
    }

    /** 滑块：4px 凹槽，已填强调色；把手 8×14 竖向凸铭牌，中间刻一道 1px 竖线。 */
    public static void slider(Palette p, double x, double y, double w, double h, double frac, boolean hovered) {
        if (w <= 4) return;
        double f = Math.max(0.0, Math.min(1.0, frac));
        double trackY = y + (h - 4.0) * 0.5;
        if (!p.isChamfer()) {
            int trackBg = p.dark ? blendColor(p.bg, p.ink, 0.16f) : blendColor(p.bg, p.ink, 0.18f);
            drawRoundedRect(x, trackY, w, 4.0, 2.0, trackBg);
            double knobD = 14.0;
            double kx = x + (w - knobD) * f;
            drawRoundedRect(x, trackY, Math.max(4.0, (kx + knobD * 0.5) - x), 4.0, 2.0, p.accent);
            int knobCol = p.dark ? 0xFFEAF0F7 : 0xFFFFFFFF;
            drawSdfPanel(kx, y + 1, knobD, knobD, knobD * 0.5,
                    knobCol, knobCol, withAlpha(p.accent, 0.85f), 1.4f,
                    p.dark ? 0.34f : 0.18f, 5.0f, 1.5f, 0f, -1f);
            return;
        }
        chamferFill(x, trackY, w, 4.0, 1.0, CORNERS_DIAG, p.well());
        chamferFrame(x, trackY, w, 4.0, 1.0, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), false);
        double handleW = 8.0, handleH = 14.0;
        double hx = x + (w - handleW) * f;
        double hy = y + (h - handleH) * 0.5;
        double fillW = Math.max(0.0, (hx + handleW * 0.5) - (x + 1.0));
        if (fillW > 1.0) {
            chamferFill(x + 1.0, trackY + 1.0, Math.min(w - 2.0, fillW), 2.0, 0, 0, p.accent);
        }
        int handleFill = hovered ? blendColor(p.plateRaised(), p.ink, p.dark ? 0.16f : 0.08f) : p.plateRaised();
        chamferFill(hx, hy, handleW, handleH, SLOT_CUT, CORNERS_DIAG, handleFill);
        chamferFrame(hx, hy, handleW, handleH, SLOT_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), true);
        chamferFill(hx + handleW * 0.5 - 0.5, hy + 3.0, 1.0, handleH - 6.0, 0, 0, p.frameOuter());
    }

    /** 进度条：凹槽高 4，已完成语义色；进行中且开启动画时 45° 光带扫过。 */
    public static void progressBar(Palette p, double x, double y, double w, double h,
                                   double ratio01, int fillArgb, boolean active) {
        if (w <= 2 || h <= 0) return;
        double f = Math.max(0.0, Math.min(1.0, ratio01));
        if (!p.isChamfer()) {
            drawRoundedRect(x, y, w, h, h * 0.5, p.trmHairline());
            if (f > 0.005) drawRoundedRect(x, y, Math.max(h, w * f), h, h * 0.5, fillArgb);
            return;
        }
        chamferFill(x, y, w, h, Math.min(1.0, h * 0.25), CORNERS_DIAG, p.well());
        if (h >= 4.0) {
            chamferFrame(x, y, w, h, 1.0, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), false);
        } else {
            chamferOutline(x, y, w, h, 0, 0, 1.0, p.frameOuter());
        }
        if (f > 0.005) {
            double pad = h >= 4.0 ? 1.0 : 0.0;
            double fw = Math.max(2.0, (w - pad * 2.0) * f);
            double fh = Math.max(1.0, h - pad * 2.0);
            chamferFill(x + pad, y + pad, fw, fh, 0, 0, fillArgb);
            if (active && animationsEnabled() && fw > 8.0) {
                float phase = (System.currentTimeMillis() % 1800L) / 1800.0f;
                drawProgressSheen(x + pad, y + pad, fw, fh, withAlpha(0xFFFFFFFF, 0.34f), phase);
            }
        }
    }

    /** 标记 / 角标：对角切 2，实心底。 */
    public static void badge(Palette p, double x, double y, double w, double h, int fillArgb) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            drawRoundedRect(x, y, w, h, MARK_RADIUS, fillArgb);
            return;
        }
        chamferFill(x, y, w, h, MARK_CUT, CORNERS_DIAG, fillArgb);
    }

    public static void centeredLabel(RtsTrueTypeFont font, RtsIcons.Icon icon, String text,
                                     double cx, double cy, int width, int color) {
        int size = Math.round(font.height());
        if (icon != null && text.isEmpty()) {
            RtsIcons.draw(icon, cx, cy, Math.min(width, size), color);
            return;
        }
        double lead = icon == null ? 0 : size + 4;
        String label = font.trimLabel(text, (float) (width - lead));
        double x = cx - (lead + font.width(label)) / 2;
        if (icon != null) RtsIcons.draw(icon, x + size * .5, cy, size, color);
        font.draw(label, x + lead, cy - font.height() / 2, color);
    }

    /** Size and paint the actual configured key together with its action. */
    public static int shortcutWidth(RtsTrueTypeFont font, String key, String action) {
        return (int) Math.ceil(font.width(key)) + 10 + (action.isBlank() ? 0 : 4 + (int) Math.ceil(font.width(action)));
    }

    public static void shortcut(Palette p, RtsTrueTypeFont font, String key, String action,
                                double x, double cy, double available, int ink) {
        if (available <= 10) return;
        String cap = font.trim(key, (float) available - 10);
        double width = Math.ceil(font.width(cap)) + 10;
        if (!p.isChamfer()) {
            drawRoundedRect(x, cy - 7.5, width, 15, 3, p.border);
            drawRoundedRect(x + 1, cy - 6.5, width - 2, 12, 2, p.surface);
        } else {
            chamferFill(x, cy - 7.5, width, 15, SLOT_CUT, CORNERS_DIAG, p.plateRaised());
            chamferFrame(x, cy - 7.5, width, 15, SLOT_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), true);
        }
        font.drawCentered(cap, x + width / 2, cy - font.height() / 2 - .5, p.ink);
        font.draw(font.trim(action, (float) (available - width - 4)), x + width + 4, cy - font.height() / 2, ink);
    }

    /**
     * 库存物品格：常态不画框（零额外绘制调用，保住千项库存性能与密度）。
     * 悬停：对角切 2 凹底（well）；选中：取景角（2px，臂长 4）；拖动目标：1px 强调色外线。
     */
    public static void inventorySlot(Palette p, double x, double y, double w, double h,
                                     boolean over, boolean selected, boolean dropTarget) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            int fill = blendColor(p.surface, p.ink, p.dark ? .085f : .095f);
            drawRoundedRect(x, y, w, h, 3, over ? hover(p) : selected ? p.trmAccentSoft() : fill);
            if (selected || dropTarget) drawRoundedOutline(x, y, w, h, 3, 1, p.accent);
            return;
        }
        if (!over && !selected && !dropTarget) return;
        if (selected) {
            chamferFill(x, y, w, h, SLOT_CUT, CORNERS_DIAG, p.accentSoft());
            brackets(p, x, y, w, h, SLOT_CUT, CORNERS_DIAG, 2.0, 4.0);
        } else if (over) {
            chamferFill(x, y, w, h, SLOT_CUT, CORNERS_DIAG, p.well());
            chamferFrame(x, y, w, h, SLOT_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), false);
        }
        if (dropTarget) {
            chamferOutline(x, y, w, h, SLOT_CUT, CORNERS_DIAG, 1.0, p.accent);
        }
    }

    /** 背包槽 / 快捷栏槽：对角切 2，凹斜面，well 底；当前槽画取景角。 */
    public static void backpackSlot(Palette p, double x, double y, double w, double h,
                                    boolean over, boolean selected, boolean dropTarget) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            int fill = blendColor(p.surface, p.ink, p.dark ? .085f : .095f);
            drawRoundedRect(x, y, w, h, 3, over ? hover(p) : selected ? p.trmAccentSoft() : fill);
            if (selected || dropTarget) drawRoundedOutline(x, y, w, h, 3, 1, p.accent);
            return;
        }
        int fill = over ? blendColor(p.well(), p.ink, p.dark ? 0.10f : 0.06f) : p.well();
        chamferFill(x, y, w, h, SLOT_CUT, CORNERS_DIAG, fill);
        chamferFrame(x, y, w, h, SLOT_CUT, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), false);
        if (selected) {
            chamferFill(x + 1, y + 1, w - 2, h - 2, Math.max(0, SLOT_CUT - 1), CORNERS_DIAG, p.accentSoft());
            brackets(p, x, y, w, h, SLOT_CUT, CORNERS_DIAG, Math.min(w, h) <= 30 ? 2.0 : 1.0, 4.0);
        } else if (dropTarget) {
            chamferOutline(x, y, w, h, SLOT_CUT, CORNERS_DIAG, 1.0, p.accent);
        }
    }

    /** 设备格：对角切 2，凸，plateRaised 底；底边 2px GT 电压色带；选中取景角（2px）；已移除去斜面。 */
    public static void deviceTile(Palette p, double x, double y, double w, double h,
                                  boolean over, boolean selected, boolean removed, int voltageArgb) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            tile(p, x, y, w, h, over, selected);
            if (voltageArgb != 0) drawRoundedRect(x + 2, y + h - 2, w - 4, 2, 0, voltageArgb);
            return;
        }
        int fill = removed ? p.plate() : (over ? hover(p) : p.plateRaised());
        chamferFill(x, y, w, h, SLOT_CUT, CORNERS_DIAG, fill);
        if (removed) {
            chamferOutline(x, y, w, h, SLOT_CUT, CORNERS_DIAG, 1.0, p.frameOuter());
        } else {
            int hi = over ? withAlpha(0xFFFFFFFF, p.dark ? 0.16f : 1.0f) : p.bevelLight();
            int lo = over ? withAlpha(0xFF000000, p.dark ? 0.50f : 0.18f) : p.bevelDark();
            chamferFrame(x, y, w, h, SLOT_CUT, CORNERS_DIAG, p.frameOuter(), hi, lo, true);
        }
        if (voltageArgb != 0 && !removed) {
            chamferFill(x + 1, y + h - 3, Math.max(2, w - SLOT_CUT - 2), 2, 0, 0, voltageArgb);
        }
        if (selected) {
            chamferFill(x + 1, y + 1, w - 2, h - 2, Math.max(0, SLOT_CUT - 1), CORNERS_DIAG, p.accentSoft());
            brackets(p, x, y, w, h, SLOT_CUT, CORNERS_DIAG, 2.0, 0);
        }
    }

    /** 通用可点击卡片 / 瓦片：对角切，凸斜面；选中时取景角 + accentSoft。 */
    public static void tile(Palette p, double x, double y, double w, double h, boolean over, boolean selected) {
        if (w <= 0 || h <= 0) return;
        if (!p.isChamfer()) {
            if (selected && w > 50) {
                selected(p, x, y, w, h, over, false);
                return;
            }
            int fill = selected ? blendColor(p.surface, p.accent, .18f) : over ? hover(p) : p.surface;
            drawRoundedRect(x, y, w, h, SLOT_RADIUS, fill);
            if (selected) drawRoundedOutline(x, y, w, h, SLOT_RADIUS, 1, p.accent);
            return;
        }
        int cut = Math.min(w, h) >= 36 ? CARD_CUT : SLOT_CUT;
        int fill = selected ? blendColor(p.plateRaised(), p.accent, p.dark ? .16f : .12f)
                : (over ? hover(p) : p.plateRaised());
        chamferFill(x, y, w, h, cut, CORNERS_DIAG, fill);
        chamferFrame(x, y, w, h, cut, CORNERS_DIAG, p.frameOuter(), p.bevelLight(), p.bevelDark(), true);
        if (selected) {
            brackets(p, x, y, w, h, cut, CORNERS_DIAG, Math.min(w, h) <= 30 ? 2.0 : 1.0, 0);
        }
    }
}
