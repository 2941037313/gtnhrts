package com.gtnhrts.ui.glass;

import com.cleanroommc.modularui.api.ITheme;
import com.gtnhrts.building.topdown.Config;
import com.gtnhrts.ui.glass.LiquidGlassRenderer.LedState;
import com.gtnhrts.ui.kit.theme.CozyColors;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.ui.theme.RtsTheme.Palette;

import static com.gtnhrts.ui.glass.LiquidGlassRenderer.*;
import static com.gtnhrts.ui.theme.RtsTheme.blendColor;
import static com.gtnhrts.ui.theme.RtsTheme.isStoneborn;
import static com.gtnhrts.ui.theme.RtsTheme.withAlpha;

/** Shared by ModularUI panels, the world HUD and the builder. Coordinates stay in the caller's frame. */
public final class CommanderSkin {
    private CommanderSkin() {}

    private static ITheme lastTheme;
    private static Palette lastBase, lastPalette;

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

    /** 客户端渲染线程调用。区分原版资源包实际生效和本地绘制的备用样式。 */
    public static boolean usesStoneborn() {
        return isStoneborn() && StonebornPack.external();
    }

    // 保留原布局和热区。像素风格采用整数描边，浅色风格保留柔和转角。
    public static void chamferFillRect(double x, double y, double w, double h, double cut, int corners, int argb) {
        chamferFill(x, y, w, h, cut, corners, argb);
    }

    public static void chamferFrameRect(double x, double y, double w, double h, double cut, int corners,
                                        int outer, int bevelHi, int bevelLo, boolean raised) {
        chamferFrame(x, y, w, h, cut, corners, outer, bevelHi, bevelLo, raised);
    }

    public static void hazardStrip(Palette p, double x, double y, double w, double h) {
        drawRoundedRect(x, y, w, h, isStoneborn() ? 0 : MARK_RADIUS, p.trmDanger());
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
        if (isStoneborn()) SkinSprite.SELECTOR.draw(x, y, w, h);
        else CozyTextures.RING.draw(x, y, w, h, p.dark ? p.accentHover : p.accent, thickness > 1 ? .94 : .72);
    }

    public static void window(Palette p, double x, double y, double w, double h, double header) {
        windowInternal(p, x, y, w, h, header, 0, p.dark ? 0xFFC8DDF4 : 0xFFFFFFFF, 1.12);
    }

    public static void dialog(Palette p, double x, double y, double w, double h, double header, boolean danger) {
        windowInternal(p, x, y, w, h, header, danger ? p.trmDanger() : 0, 0xFFFFFFFF, 1);
    }

    private static void windowInternal(Palette p, double x, double y, double w, double h,
                                       double header, int alert, int tint, double density) {
        if (w < 8 || h < 8) return;
        if (isStoneborn()) {
            SkinSprite.WINDOW.draw(x, y, w, h, tint | 0xFFFFFF);
            // 只压暗正文背景，保留外围金属、铆钉和四边中央雕花的原色。
            if (usesStoneborn()) drawRoundedRect(x + 4, y + 4, w - 8, h - 8, 0, 0x480D0A07);
        } else CozyTextures.panel(p.dark).draw(x, y, w, h, tint, density);
        if (header > 4 && header < h - 4) divider(p, x + 4, y + header - 1, w - 8, true);
        if (alert != 0 && w > 20) drawRoundedRect(x + 9, y + 2, w - 18, 2, isStoneborn() ? 0 : 1, alert);
    }

    public static void island(Palette p, double x, double y, double w, double h, double header,
                              int alertColor, boolean alert, boolean glass) {
        int tone = alert ? (alertColor != 0 ? alertColor : p.trmWarn()) : 0;
        windowInternal(p, x, y, w, h, header, tone, glass ? 0xE8FFFFFF : 0xFFFFFFFF, .88);
    }

    private static void raisedPanel(Palette p, double x, double y, double w, double h) {
        if (isStoneborn()) {
            SkinSprite.PLATE.draw(x, y, w, h);
            return;
        }
        CozyTextures.panel(p.dark).draw(x, y, w, h, 0xFFFFFFFF, .98);
        if (w < 18 || h < 12) return;
        // 使用包内的透明槽位高光，仅提亮正面，露出上边白线和下沿的暗投影。
        CozyTextures.GLOW.draw(x + 2, y + 2, w - 4, h - 6,
                p.dark ? 0x35D8E1FF : 0xEAFFFFFF, 1.18);
    }

    public static void surface(Palette p, double x, double y, double w, double h, boolean accent) {
        raisedPanel(p, x, y, w, h);
        if (accent) highlight(p, x, y, w, h, true);
    }

    /** 只补内圈，不能覆盖底下已有的内容或槽位。 */
    public static void section(Palette p, double x, double y, double w, double h) {
        if (w < 6 || h < 6) return;
        if (isStoneborn()) drawRoundedOutline(x, y, w, h, 0, 1, p.trmHairline());
        else CozyTextures.RING.draw(x, y, w, h, p.dark ? 0x48FFFFFF : 0x50FFFFFF, .78);
    }

    public static void panel(Palette p, double x, double y, double w, double h) {
        surface(p, x, y, w, h, false);
    }

    public static void tooltipBox(Palette p, double x, double y, double w, double h) {
        if (isStoneborn()) SkinSprite.FIELD.draw(x, y, w, h);
        else (p.dark ? CozyTextures.TOOLTIP : CozyTextures.WINDOW).draw(x, y, w, h, 0xFFFFFFFF, .72);
    }

    public static void dropdownBox(Palette p, double x, double y, double w, double h, double header) {
        windowInternal(p, x, y, w, h, header, 0, 0xFFFFFFFF, 1);
    }

    public static void toastBox(Palette p, double x, double y, double w, double h, int toneArgb) {
        panel(p, x, y, w, h);
        if (w > 12 && h > 12) drawRoundedRect(x + 5, y + 5, 3, h - 11, isStoneborn() ? 0 : 1.5, toneArgb);
    }

    public static int hover(Palette p) {
        return pressed() ? blendColor(p.hover, 0xFF000000, p.dark ? .16f : .08f) : p.hover;
    }

    private static boolean pressed() {
        return org.lwjgl.input.Mouse.isCreated() && org.lwjgl.input.Mouse.isButtonDown(0);
    }

    /** 按实际按钮底图选择前景色。实心状态色的前景仍由 Palette 控制。 */
    public static int buttonInk(boolean enabled) {
        if (isStoneborn()) return enabled ? ForgePalette.BUTTON_INK : ForgePalette.DISABLED_TEXT;
        return enabled ? CozyColors.BUTTON_INK : CozyColors.DISABLED_TEXT;
    }

    public static void primary(Palette p, double x, double y, double w, double h, boolean over) {
        primary(p, x, y, w, h, over, true, false);
    }

    public static void primary(Palette p, double x, double y, double w, double h,
                               boolean over, boolean enabled, boolean focused) {
        button(x, y, w, h, over, enabled, focused, true);
    }

    public static void outline(Palette p, double x, double y, double w, double h, boolean over) {
        outline(p, x, y, w, h, over, true, false);
    }

    public static void outline(Palette p, double x, double y, double w, double h,
                               boolean over, boolean enabled, boolean focused) {
        button(x, y, w, h, over, enabled, focused, false);
    }

    private static void button(double x, double y, double w, double h, boolean over, boolean enabled,
                               boolean focused, boolean primary) {
        if (w <= 0 || h <= 0) return;
        double press = enabled && over && pressed() && h > 6 ? 1 : 0;
        if (isStoneborn()) {
            var face = !enabled ? SkinSprite.BUTTON_DISABLED
                    : primary || over || focused ? SkinSprite.BUTTON_ACTIVE : SkinSprite.BUTTON;
            face.draw(x, y + press, w, h - press);
            if (enabled && over) highlightMetal(x, y + press, w, h - press, press != 0);
            if (enabled && focused) SkinSprite.SELECTOR.draw(x, y, w, h);
            return;
        }
        CozyTextures sprite = !enabled ? CozyTextures.DISABLED
                : primary || over || focused ? CozyTextures.HIGHLIGHT : CozyTextures.BUTTON;
        sprite.draw(x, y + press, w, h - press);
        if (enabled && primary && over && press == 0) CozyTextures.GLOW.draw(x + 1, y + 1, w - 2, h - 4, 0x80FFFFFF, .9);
        if (enabled && focused) CozyTextures.RING.draw(x, y, w, h, 0xFFFFFFFF, .8);
    }

    /** 警告按钮的文字颜色由调用方给出，底色始终与当前面板明度相符。 */
    public static void danger(Palette p, double x, double y, double w, double h, boolean over, boolean enabled) {
        if (isStoneborn()) {
            (enabled ? SkinSprite.BUTTON : SkinSprite.BUTTON_DISABLED).draw(x, y, w, h);
            if (enabled) {
                drawRoundedRect(x + 1, y + 1, w - 2, h - 2, 0, withAlpha(ForgePalette.RED_FILL, over ? .88f : .56f));
                drawRoundedOutline(x, y, w, h, 0, 1, p.trmDanger());
            }
            return;
        }
        raisedPanel(p, x, y, w, h);
        if (enabled) {
            if (over) CozyTextures.GLOW.draw(x, y, w, h, p.trmDanger(), .9);
            CozyTextures.RING.draw(x, y, w, h, withAlpha(p.trmDanger(), over ? 1f : .66f), .75);
        }
    }

    private static void highlightMetal(double x, double y, double w, double h, boolean down) {
        if (w <= 2 || h <= 2) return;
        drawRoundedRect(x + 1, y + 1, w - 2, h - 2, 0, down ? 0x6B130D08 : 0x20F0BD65);
    }

    private static void highlight(Palette p, double x, double y, double w, double h, boolean strong) {
        if (isStoneborn()) {
            drawRoundedRect(x, y, w, h, 0, withAlpha(p.accent, strong ? .19f : .10f));
            return;
        }
        int tone = p.dark ? CozyColors.LAVENDER_EDGE : CozyColors.BUTTON_HOVER_BASE;
        CozyTextures.GLOW.draw(x, y, w, h, withAlpha(tone, strong ? .84f : .44f), .9);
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
        if (isStoneborn()) {
            double offset = selected ? 0 : 2;
            (selected || over ? SkinSprite.BUTTON_ACTIVE : SkinSprite.BUTTON).draw(x, y + offset, w, h - offset);
            if (selected) SkinSprite.GOLD.draw(x + 2, y + h - 3, w - 4, 2);
            if (over) highlightMetal(x, y + offset, w, h - offset, pressed());
            return;
        }
        // JEI 的标签底边与面板平齐。选中时保留高光，普通标签稍低，文字基线与热区不动。
        double lift = selected ? 0 : Math.min(2, h * .1);
        int tint = p.dark ? (selected ? 0xFF494558 : 0xFF57525F) : (selected ? 0xFFFFFFFF : 0x70FFFFFF);
        (selected ? CozyTextures.TAB_ACTIVE : CozyTextures.TAB).draw(x, y + lift, w, h - lift, tint, .95);
        if (over || selected) highlight(p, x + 1, y + lift + 1, w - 2, h - lift - 2, over);
        if (selected && w > 9) drawRoundedRect(x + 4, y + h - 3, w - 8, 2, 1, p.accent);
    }

    public static void selected(Palette p, double x, double y, double w, double h, boolean over, boolean tab) {
        if (tab) {
            tab(p, x, y, w, h, over, true);
        } else {
            highlight(p, x, y, w, h, true);
            if (h > 8) drawRoundedRect(x + 1, y + 3, 2, h - 6, isStoneborn() ? 0 : 1, p.accent);
        }
    }

    /** 调用方把已经按最小高度限幅的滑块长度除以轨道长度作为 visibleFraction。 */
    public static void scrollbar(Palette p, double x, double y, double w, double h,
                                 double fraction, double visibleFraction, boolean over) {
        if (w <= 0 || h <= 0 || visibleFraction <= 0) return;
        double length = h * Math.min(1, visibleFraction);
        double thumbY = y + (h - length) * Math.max(0, Math.min(1, fraction));
        if (isStoneborn()) {
            SkinSprite.TRACK.draw(x, y, w, h);
            SkinSprite.GOLD.draw(x, thumbY, w, length, over ? 0xFFFFFFFF : 0xFFD3CCBE);
            return;
        }
        CozyTextures.SCROLL_TRACK.draw(x, y, w, h);
        if (over) CozyTextures.HIGHLIGHT.draw(x, thumbY, w, length);
        else CozyTextures.SCROLL_THUMB.draw(x, thumbY, w, length);
    }

    /** 保留 35×18 的开关热区和连续位置。勾选图案来自原生复选框。 */
    public static void toggle(Palette p, double x, double cy, double position, boolean enabled) {
        double fraction = Math.max(0, Math.min(1, position));
        int tint = enabled ? 0xFFFFFFFF : 0xA8FFFFFF;
        if (isStoneborn()) {
            SkinSprite.TRACK.draw(x, cy - 9, 35, 18, tint);
            double thumb = x + 2 + Math.round(17 * fraction);
            if (fraction >= .5) {
                SkinSprite.CHECK.draw(x + 2, cy - 7, 14, 14, tint);
                SkinSprite.GOLD.draw(thumb, cy - 7, 14, 14, tint);
            } else SkinSprite.PLATE.draw(thumb, cy - 7, 14, 14, tint);
            return;
        }
        CozyTextures.INPUT.draw(x, cy - 9, 35, 18, tint, .92);
        if (enabled && fraction > 0) {
            CozyTextures.GLOW.draw(x + 1, cy - 8, 33, 16, withAlpha(CozyColors.BUTTON_HOVER, (float) fraction), .95);
        }
        (fraction >= .5 ? CozyTextures.CHECK : CozyTextures.BUTTON)
                .draw(x + 2 + 17 * fraction, cy - 7, 14, 14, tint, .72);
    }

    public static void inputBox(Palette p, double x, double y, double w, double h, boolean hovered, boolean focused) {
        if (w <= 0 || h <= 0) return;
        if (isStoneborn()) {
            SkinSprite.FIELD.draw(x, y, w, h);
            if (hovered || focused) drawRoundedOutline(x, y, w, h, 0, 1, focused ? p.accent : ForgePalette.BORDER);
            return;
        }
        // 资源包仅含深底输入框。浅色主题先铺浅底，降低内凹阴影的强度，保留深色输入文字的对比度。
        if (!p.dark) drawRoundedRect(x, y, w, h, BUTTON_RADIUS, CozyColors.LIGHT_INPUT);
        (hovered || focused ? CozyTextures.INPUT_ACTIVE : CozyTextures.INPUT)
                .draw(x, y, w, h, p.dark ? 0xFFFFFFFF : 0x30FFFFFF, 1);
        if (focused) CozyTextures.RING.draw(x, y, w, h, p.accent, .92);
        else if (!p.dark) CozyTextures.RING.draw(x, y, w, h, hovered ? withAlpha(p.accent, .56f) : 0x98FFFFFF, .85);
    }

    public static void slider(Palette p, double x, double y, double w, double h, double frac, boolean hovered) {
        if (w <= 4 || h <= 0) return;
        double f = Math.max(0, Math.min(1, frac));
        double knobW = Math.min(w, 8), knobH = Math.min(h, 16);
        double left = x + (w - knobW) * f;
        double top = y + (h - knobH) * .5;
        double trackH = Math.min(h, 8);
        double trackY = y + (h - trackH) * .5;
        if (isStoneborn()) {
            SkinSprite.TRACK.draw(x, trackY, w, trackH);
            if (f > 0 && trackH > 2) {
                drawRoundedRect(x + 1, trackY + 1, left + knobW * .5 - x - 1, trackH - 2, 0, ForgePalette.GOLD);
            }
            SkinSprite.GOLD.draw(left, top, knobW, knobH);
            if (hovered) drawRoundedOutline(left, top, knobW, knobH, 0, 1, ForgePalette.GOLD_HOVER);
            return;
        }
        CozyTextures.SLIDER.draw(x, trackY, w, trackH);
        if (f > 0 && trackH > 3) {
            drawRoundedRect(x + 1.5, trackY + 1.5, left + knobW * .5 - x - 1.5, trackH - 3, 2, CozyColors.LAVENDER);
        }
        if (hovered) {
            int frame = animationsEnabled() ? CozyTextures.handleFrame(System.currentTimeMillis()) : 3;
            drawCozy(CozyTextures.HANDLE_ACTIVE, left, top, knobW, knobH, 0xFFFFFFFF, 1, frame);
        } else CozyTextures.HANDLE.draw(left, top, knobW, knobH);
    }

    public static void progressBar(Palette p, double x, double y, double w, double h,
                                   double ratio01, int fillArgb, boolean active) {
        if (w <= 2 || h <= 0) return;
        if (isStoneborn()) SkinSprite.TRACK.draw(x, y, w, h);
        else CozyTextures.SLIDER.draw(x, y, w, h);
        double padding = h >= 5 ? 1 : 0;
        double filled = (w - 2 * padding) * Math.max(0, Math.min(1, ratio01));
        if (filled <= 0) return;
        double innerH = h - 2 * padding;
        drawRoundedRect(x + padding, y + padding, filled, innerH, isStoneborn() ? 0 : innerH * .5, fillArgb);
        if (active && animationsEnabled() && filled > 8) {
            float phase = System.currentTimeMillis() % 1800L / 1800f;
            drawProgressSheen(x + padding, y + padding, filled, innerH, 0x56FFFFFF, phase);
        }
    }

    public static void badge(Palette p, double x, double y, double w, double h, int fillArgb) {
        drawRoundedRect(x, y, w, h, isStoneborn() ? 0 : MARK_RADIUS, fillArgb);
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
        if (isStoneborn()) SkinSprite.BUTTON.draw(x, cy - 7.5, width, 15);
        else CozyTextures.BUTTON.draw(x, cy - 7.5, width, 15, 0xFFFFFFFF, .68);
        font.drawCentered(cap, x + width / 2, cy - font.height() / 2 - .5, buttonInk(true));
        font.draw(font.trim(action, (float) (available - width - 4)), x + width + 4, cy - font.height() / 2, ink);
    }

    private static CozyTextures slot(Palette p) {
        return p.dark ? CozyTextures.SLOT_DARK : CozyTextures.SLOT;
    }

    public static void inventoryGrid(Palette p, int columns, int pitch, int count, int insetY) {
        drawSlotGrid(columns, pitch, count, insetY);
    }

    public static void inventoryHover(double x, double y, double w, double h) {
        if (isStoneborn()) highlightMetal(x, y, w, h, false);
        else CozyTextures.GLOW.draw(x, y, w, h);
    }

    public static void inventorySlot(Palette p, double x, double y, double w, double h,
                                     boolean over, boolean selected, boolean dropTarget) {
        if (w <= 0 || h <= 0) return;
        if (isStoneborn()) {
            SkinSprite.SLOT.draw(x, y, w, h);
            if (over) inventoryHover(x, y, w, h);
            if (selected) SkinSprite.SELECTOR.draw(x, y, w, h);
            if (dropTarget) drawRoundedOutline(x, y, w, h, 0, 1, ForgePalette.TEAL);
            return;
        }
        CozyTextures base = selected ? CozyTextures.SLOT_ACTIVE : slot(p);
        base.draw(x, y, w, h, 0xFFFFFFFF, .85);
        if (over) inventoryHover(x, y, w, h);
        if (dropTarget) CozyTextures.RING.draw(x, y, w, h, CozyColors.TEAL, .95);
    }

    public static void backpackSlot(Palette p, double x, double y, double w, double h,
                                    boolean over, boolean selected, boolean dropTarget) {
        inventorySlot(p, x, y, w, h, over, selected, dropTarget);
    }

    public static void deviceTile(Palette p, double x, double y, double w, double h,
                                  boolean over, boolean selected, boolean removed, int voltageArgb) {
        if (w <= 0 || h <= 0) return;
        if (removed) {
            if (isStoneborn()) SkinSprite.TRACK.draw(x, y, w, h);
            else CozyTextures.SLOT_DARK.draw(x, y, w, h, p.dark ? 0xBBFFFFFF : 0x66FFFFFF, .78);
            if (over) inventoryHover(x, y, w, h);
            if (selected) brackets(p, x, y, w, h, SLOT_RADIUS, CORNERS_ALL, 2, 0);
            return;
        }
        inventorySlot(p, x, y, w, h, over, selected, false);
        if (voltageArgb != 0 && w > 7 && h > 5) {
            drawRoundedRect(x + 3, y + h - 4, w - 6, 2, isStoneborn() ? 0 : 1, voltageArgb);
        }
    }

    public static void tile(Palette p, double x, double y, double w, double h, boolean over, boolean selected) {
        if (w <= 0 || h <= 0) return;
        raisedPanel(p, x, y, w, h);
        if (selected || over) highlight(p, x + 1, y + 1, w - 2, h - 3, selected);
        if (selected) brackets(p, x, y, w, h, SLOT_RADIUS, CORNERS_ALL, 1, 0);
    }
}
