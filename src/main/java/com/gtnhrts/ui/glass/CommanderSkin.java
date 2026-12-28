package com.gtnhrts.ui.glass;

import com.cleanroommc.modularui.api.ITheme;
import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.ui.glass.LiquidGlassRenderer.LedState;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.ui.theme.RtsTheme.Palette;

import java.util.EnumMap;

import static com.gtnhrts.ui.glass.LiquidGlassRenderer.*;
import static com.gtnhrts.ui.theme.RtsTheme.blendColor;
import static com.gtnhrts.ui.theme.RtsTheme.withAlpha;

/** Shared by ModularUI panels, the world HUD and the builder. Coordinates stay in the caller's frame. */
public final class CommanderSkin {
    private CommanderSkin() {}

    private record CachedPalette(ITheme theme, Palette base, Palette result) {}
    private static final EnumMap<RtsTheme.UiStyle, CachedPalette> COLORS = new EnumMap<>(RtsTheme.UiStyle.class);

    static void invalidateResources() {
        COLORS.clear();
        RtsTheme.invalidateResources();
    }

    public static String themeId() {
        return RtsTheme.active().modularId();
    }

    public static Palette palette() {
        return palette(ITheme.get(themeId()));
    }

    /** ModularUI replaces its theme objects on resource reload. Do not keep stale HUD colours. */
    public static Palette palette(ITheme theme) {
        var style = RtsTheme.style();
        var cached = COLORS.get(style);
        if (theme == null || !themeId().equals(theme.getId())) return RtsTheme.resolvedPalette();
        if (cached != null && cached.theme != theme) {
            invalidateResources();
            cached = null;
        }
        var base = RtsTheme.resolvedPalette();
        if (cached != null && cached.base == base) return cached.result;
        var panel = theme.getPanelTheme().getTheme();
        var button = theme.getButtonTheme().getTheme();
        var hover = theme.getButtonTheme().getHoverTheme();
        var result = RtsTheme.withOverrides(new Palette(panel.getColor(), button.getColor(), hover.getColor(),
                panel.getTextColor(), panel.getIconColor(), button.getIconColor(), hover.getIconColor(),
                theme.getTextFieldTheme().getTheme().getColor(), theme.getToggleButtonTheme().getTheme().getColor(),
                theme.getScrollbarTheme().getTheme().getColor(), base.dark,
                RtsTheme.NameplateTokens.forTheme(style)));
        COLORS.put(style, new CachedPalette(theme, base, result));
        return result;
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

    /** 客户端渲染线程调用。区分原版资源包实际生效和本地绘制的备用样式。 */
    public static boolean usesStoneborn() {
        return RtsTheme.isStoneborn() && SkinAtlas.active().external();
    }

    public static void chamferFillRect(double x, double y, double w, double h, double cut, int corners, int argb) {
        chamferFill(x, y, w, h, cut, corners, argb);
    }

    public static void chamferFrameRect(double x, double y, double w, double h, double cut, int corners,
                                        int outer, int bevelHi, int bevelLo, boolean raised) {
        chamferFrame(x, y, w, h, cut, corners, outer, bevelHi, bevelLo, raised);
    }

    public static void hazardStrip(Palette p, double x, double y, double w, double h) {
        drawRoundedRect(x, y, w, h, 0, p.trmDanger());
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
        drawRoundedRect(x, y, horizontal ? length : 1, horizontal ? 1 : length, 0, p.trmHairline());
    }

    public static void brackets(Palette p, double x, double y, double w, double h,
                                double cut, int corners, double thickness, double arm) {
        if (p.clearStyle()) {
            drawRoundedOutline(x, y, w, h, SLOT_RADIUS, (float) thickness, p.accent);
            return;
        }
        SkinSprite.SELECTOR.draw(x, y, w, h);
    }

    public static void window(Palette p, double x, double y, double w, double h, double header) {
        frame(p, x, y, w, h, header, 0, 0xFFFFFFFF);
    }

    public static void dialog(Palette p, double x, double y, double w, double h, double header, boolean danger) {
        frame(p, x, y, w, h, header, danger ? p.trmDanger() : 0, 0xFFFFFFFF);
    }

    private static void frame(Palette p, double x, double y, double w, double h, double header, int alert, int tint) {
        if (w < 8 || h < 8) return;
        if (p.clearStyle()) {
            drawRoundedRect(x, y + 2, w, h, 13, withAlpha(p.ink, .13f));
            drawRoundedRect(x, y, w, h, 13, withAlpha(p.bg, (tint >>> 24) / 255f));
            drawRoundedOutline(x, y, w, h, 13, 1, p.frameOuter());
        } else SkinSprite.WINDOW.draw(x, y, w, h, tint);
        if (header > 4 && header < h - 4) divider(p, x + 4, y + header - 1, w - 8, true);
        if (alert != 0 && w > 20) drawRoundedRect(x + 9, y + 2, w - 18, 2, 0, alert);
    }

    public static void island(Palette p, double x, double y, double w, double h, double header,
                              int alertColor, boolean alert, boolean glass) {
        int tone = alert ? (alertColor != 0 ? alertColor : p.trmWarn()) : 0;
        frame(p, x, y, w, h, header, tone, glass ? 0xE8FFFFFF : 0xFFFFFFFF);
    }

    public static void surface(Palette p, double x, double y, double w, double h, boolean accent) {
        if (p.clearStyle()) {
            drawRoundedRect(x, y, w, h, 9, p.plate());
            drawRoundedOutline(x, y, w, h, 9, 1, p.trmHairline());
        } else SkinSprite.PLATE.draw(x, y, w, h);
        if (accent) highlight(p, x, y, w, h, true);
    }

    /** 只补内圈，不能覆盖底下已有的内容或槽位。 */
    public static void section(Palette p, double x, double y, double w, double h) {
        if (w >= 6 && h >= 6) drawRoundedOutline(x, y, w, h, p.clearStyle() ? 8 : 0, 1, p.trmHairline());
    }

    public static void panel(Palette p, double x, double y, double w, double h) {
        surface(p, x, y, w, h, false);
    }

    public static void tooltipBox(Palette p, double x, double y, double w, double h) {
        if (p.clearStyle()) surface(p, x, y, w, h, false);
        else SkinSprite.FIELD.draw(x, y, w, h);
    }

    public static void dropdownBox(Palette p, double x, double y, double w, double h, double header) {
        window(p, x, y, w, h, header);
    }

    public static void toastBox(Palette p, double x, double y, double w, double h, int toneArgb) {
        panel(p, x, y, w, h);
        if (w > 12 && h > 12) drawRoundedRect(x + 5, y + 5, 3, h - 11, 0, toneArgb);
    }

    public static int hover(Palette p) {
        return pressed() ? blendColor(p.hover, 0xFF000000, p.dark ? .16f : .08f) : p.hover;
    }

    private static boolean pressed() {
        return org.lwjgl.input.Mouse.isCreated() && org.lwjgl.input.Mouse.isButtonDown(0);
    }

    public static int buttonInk(boolean enabled) {
        return SkinSprite.buttonInk(RtsTheme.style(), enabled);
    }

    public static int primaryInk(Palette p, boolean enabled) {
        return enabled && p.clearStyle() ? p.onAccent() : buttonInk(enabled);
    }

    public static void primary(Palette p, double x, double y, double w, double h, boolean over) {
        primary(p, x, y, w, h, over, true, false);
    }

    public static void primary(Palette p, double x, double y, double w, double h,
                               boolean over, boolean enabled, boolean focused) {
        button(p, x, y, w, h, over, enabled, focused, true);
    }

    public static void outline(Palette p, double x, double y, double w, double h, boolean over) {
        outline(p, x, y, w, h, over, true, false);
    }

    public static void outline(Palette p, double x, double y, double w, double h,
                               boolean over, boolean enabled, boolean focused) {
        button(p, x, y, w, h, over, enabled, focused, false);
    }

    private static void button(Palette p, double x, double y, double w, double h, boolean over, boolean enabled,
                               boolean focused, boolean primary) {
        if (w <= 0 || h <= 0) return;
        double press = enabled && over && pressed() && h > 6 ? 1 : 0;
        if (p.clearStyle()) {
            int fill = !enabled ? p.nav : primary ? (over ? p.accentHover : p.accent) : over ? hover(p) : p.surface;
            drawRoundedRect(x, y + press, w, h - press, 7, fill);
            if (focused || !primary) drawRoundedOutline(x, y + press, w, h - press, 7, 1,
                    focused ? p.accent : over && enabled ? p.trmFocusLine() : p.trmLine());
            return;
        }
        var face = !enabled ? SkinSprite.BUTTON_DISABLED
                : primary || over || focused ? SkinSprite.BUTTON_ACTIVE : SkinSprite.BUTTON;
        face.draw(x, y + press, w, h - press);
        if (enabled && over) highlightFace(p, x, y + press, w, h - press, press != 0);
        if (enabled && focused) SkinSprite.SELECTOR.draw(x, y, w, h);
    }

    public static void danger(Palette p, double x, double y, double w, double h, boolean over, boolean enabled) {
        if (p.clearStyle()) {
            drawRoundedRect(x, y, w, h, 7, enabled ? withAlpha(p.trmDanger(), over ? .16f : .09f) : p.nav);
            return;
        }
        (enabled ? SkinSprite.PLATE : SkinSprite.BUTTON_DISABLED).draw(x, y, w, h);
        if (enabled) {
            drawRoundedRect(x + 1, y + 1, w - 2, h - 2, 0, withAlpha(p.trmDanger(), over ? .13f : .06f));
            drawRoundedOutline(x, y, w, h, 0, 1, p.trmDanger());
        }
    }

    private static void highlightFace(Palette p, double x, double y, double w, double h, boolean down) {
        if (w <= 2 || h <= 2) return;
        int tint = down ? withAlpha(p.frameOuter(), .42f) : withAlpha(p.accent, .125f);
        drawRoundedRect(x + 1, y + 1, w - 2, h - 2, p.clearStyle() ? 4 : 0, tint);
    }

    private static void highlight(Palette p, double x, double y, double w, double h, boolean strong) {
        drawRoundedRect(x, y, w, h, p.clearStyle() ? 6 : 0, withAlpha(p.accent, strong ? .16f : .09f));
    }

    public static void textButton(Palette p, double x, double y, double w, double h, boolean over, boolean enabled) {
        if (enabled && over) highlight(p, x, y, w, h, pressed());
    }

    public static void iconButton(Palette p, double x, double y, double w, double h,
                                  boolean over, boolean open, boolean enabled) {
        if (open) selected(p, x, y, w, h, over, false);
        else textButton(p, x, y, w, h, over, enabled);
    }

    public static void tab(Palette p, double x, double y, double w, double h, boolean over, boolean selected) {
        if (w < 4 || h < 4) return;
        if (p.clearStyle()) {
            if (over) drawRoundedRect(x + 2, y, w - 4, h - 3, 6, hover(p));
            divider(p, x - 1, y + h - 1, w + 2, true);
            double line = Math.max(2, Math.min(78, w * .68));
            if (selected) drawRoundedRect(x + (w - line) / 2, y + h - 2, line, 2.5, 1.25, p.accent);
            return;
        }
        double offset = selected ? 0 : 2;
        (selected || over ? SkinSprite.TAB_ACTIVE : SkinSprite.TAB).draw(x, y + offset, w, h - offset);
        if (selected) drawRoundedRect(x + 2, y + h - 3, w - 4, 2, 0, p.accent);
        if (over) highlightFace(p, x, y + offset, w, h - offset, pressed());
    }

    public static void selected(Palette p, double x, double y, double w, double h, boolean over, boolean tab) {
        if (tab) {
            tab(p, x, y, w, h, over, true);
        } else {
            highlight(p, x, y, w, h, true);
            if (h > 8) drawRoundedRect(x + 1, y + 3, 2, h - 6, 0, p.accent);
        }
    }

    /** 调用方把已经按最小高度限幅的滑块长度除以轨道长度作为 visibleFraction。 */
    public static void scrollbar(Palette p, double x, double y, double w, double h,
                                 double fraction, double visibleFraction, boolean over) {
        if (w <= 0 || h <= 0 || visibleFraction <= 0) return;
        double length = h * Math.min(1, visibleFraction);
        double thumbY = y + (h - length) * Math.max(0, Math.min(1, fraction));
        if (p.clearStyle()) drawRoundedRect(x, thumbY, w, length, w / 2, over ? p.accent : withAlpha(p.muted, .42f));
        else {
            SkinSprite.TRACK.draw(x, y, w, h);
            SkinSprite.ACCENT.draw(x, thumbY, w, length, over ? 0xFFFFFFFF : 0xFFE1E1E1);
        }
    }

    public static void toggle(Palette p, double x, double cy, double position, boolean enabled) {
        double fraction = Math.max(0, Math.min(1, position));
        if (p.clearStyle()) {
            drawRoundedRect(x, cy - 9, 35, 18, 9, enabled ? blendColor(p.border, p.accent, (float) fraction) : p.nav);
            drawCircle(x + 9 + Math.round(17 * fraction), cy, 7, 0xFFFFFFFF);
            return;
        }
        int tint = enabled ? 0xFFFFFFFF : 0xA8FFFFFF;
        SkinSprite.TRACK.draw(x, cy - 9, 35, 18, tint);
        double thumb = x + 2 + Math.round(17 * fraction);
        if (fraction >= .5) {
            SkinSprite.CHECK.draw(x + 2, cy - 7, 14, 14, tint);
            SkinSprite.ACCENT.draw(thumb, cy - 7, 14, 14, tint);
        } else SkinSprite.PLATE.draw(thumb, cy - 7, 14, 14, tint);
    }

    public static void inputBox(Palette p, double x, double y, double w, double h, boolean hovered, boolean focused) {
        if (w <= 0 || h <= 0) return;
        if (p.clearStyle()) {
            drawRoundedRect(x, y, w, h, 7, focused ? p.surface : p.input);
            drawRoundedOutline(x, y, w, h, 7, focused ? 1.5f : 1f, focused ? p.accent : hovered ? p.trmFocusLine() : p.trmLine());
            return;
        }
        SkinSprite.FIELD.draw(x, y, w, h);
        if (hovered || focused) drawRoundedOutline(x, y, w, h, 0, 1, focused ? p.accent : p.border);
    }

    public static void slider(Palette p, double x, double y, double w, double h, double frac, boolean hovered) {
        if (w <= 4 || h <= 0) return;
        double f = Math.max(0, Math.min(1, frac));
        double knobW = Math.min(w, 8), knobH = Math.min(h, 16);
        double left = x + (w - knobW) * f;
        double top = y + (h - knobH) * .5;
        double trackH = Math.min(h, 8);
        double trackY = y + (h - trackH) * .5;
        SkinSprite.TRACK.draw(x, trackY, w, trackH);
        if (f > 0 && trackH > 2)
            drawRoundedRect(x + 1, trackY + 1, left + knobW * .5 - x - 1, trackH - 2, 0, p.accent);
        SkinSprite.ACCENT.draw(left, top, knobW, knobH);
        if (hovered) drawRoundedOutline(left, top, knobW, knobH, 0, 1, p.accentHover);
    }

    public static void progressBar(Palette p, double x, double y, double w, double h,
                                   double ratio01, int fillArgb, boolean active) {
        if (w <= 2 || h <= 0) return;
        SkinSprite.TRACK.draw(x, y, w, h);
        double padding = h >= 5 ? 1 : 0;
        double filled = (w - 2 * padding) * Math.max(0, Math.min(1, ratio01));
        if (filled <= 0) return;
        double innerH = h - 2 * padding;
        drawRoundedRect(x + padding, y + padding, filled, innerH, 0, fillArgb);
        if (active && animationsEnabled() && filled > 8) {
            float phase = System.currentTimeMillis() % 1800L / 1800f;
            drawProgressSheen(x + padding, y + padding, filled, innerH, 0x56FFFFFF, phase);
        }
    }

    public static void badge(Palette p, double x, double y, double w, double h, int fillArgb) {
        drawRoundedRect(x, y, w, h, p.clearStyle() ? 5 : 0, fillArgb);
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
        SkinSprite.BUTTON.draw(x, cy - 7.5, width, 15);
        font.drawCentered(cap, x + width / 2, cy - font.height() / 2 - .5, buttonInk(true));
        font.draw(font.trim(action, (float) (available - width - 4)), x + width + 4, cy - font.height() / 2, ink);
    }

    public static void inventoryGrid(Palette p, int columns, int pitch, int count, int insetY) {
        drawSlotGrid(columns, pitch, count, insetY, slotTint(p));
    }

    private static int slotTint(Palette p) {
        return p.dark ? 0xFFFFFFFF : 0xFFE1E9F1;
    }

    public static void inventoryHover(double x, double y, double w, double h) {
        highlightFace(palette(), x, y, w, h, false);
    }

    public static void inventorySlot(Palette p, double x, double y, double w, double h,
                                     boolean over, boolean selected, boolean dropTarget) {
        if (w <= 0 || h <= 0) return;
        if (p.clearStyle()) {
            int well = p.dark ? p.well() : RtsTheme.blendColor(p.well(), p.ink, .075f);
            drawRoundedRect(x, y, w, h, 4, over || selected ? p.hover : well);
            drawRoundedOutline(x, y, w, h, 4, 1, dropTarget ? p.trmOk() : selected ? p.accent : p.trmHairline());
            return;
        }
        SkinSprite.SLOT.draw(x, y, w, h, slotTint(p));
        if (over) highlightFace(p, x, y, w, h, false);
        if (selected) SkinSprite.SELECTOR.draw(x, y, w, h);
        if (dropTarget) drawRoundedOutline(x, y, w, h, 0, 1, p.trmOk());
    }

    public static void backpackSlot(Palette p, double x, double y, double w, double h,
                                    boolean over, boolean selected, boolean dropTarget) {
        inventorySlot(p, x, y, w, h, over, selected, dropTarget);
    }

    public static void deviceTile(Palette p, double x, double y, double w, double h,
                                  boolean over, boolean selected, boolean removed, int voltageArgb) {
        if (w <= 0 || h <= 0) return;
        if (removed) {
            SkinSprite.TRACK.draw(x, y, w, h);
            if (over) inventoryHover(x, y, w, h);
            if (selected) brackets(p, x, y, w, h, SLOT_RADIUS, CORNERS_ALL, 2, 0);
            return;
        }
        inventorySlot(p, x, y, w, h, over, selected, false);
        if (voltageArgb != 0 && w > 7 && h > 5) {
            drawRoundedRect(x + 3, y + h - 4, w - 6, 2, 0, voltageArgb);
        }
    }

    public static void tile(Palette p, double x, double y, double w, double h, boolean over, boolean selected) {
        if (w <= 0 || h <= 0) return;
        if (p.clearStyle()) {
            drawRoundedRect(x, y, w, h, 6, over || selected ? p.hover : p.surface);
            drawRoundedOutline(x, y, w, h, 6, 1, selected ? p.accent : p.trmHairline());
            return;
        }
        SkinSprite.PLATE.draw(x, y, w, h);
        if (selected || over) highlight(p, x + 1, y + 1, w - 2, h - 3, selected);
        if (selected) brackets(p, x, y, w, h, SLOT_RADIUS, CORNERS_ALL, 1, 0);
    }
}
