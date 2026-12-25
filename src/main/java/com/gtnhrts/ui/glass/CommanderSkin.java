package com.gtnhrts.ui.glass;

import com.cleanroommc.modularui.api.ITheme;
import com.gtnhrts.ui.theme.RtsTheme;
import com.gtnhrts.ui.theme.RtsTheme.Palette;

import static com.gtnhrts.ui.glass.LiquidGlassRenderer.drawGrain;
import static com.gtnhrts.ui.glass.LiquidGlassRenderer.drawRoundedGradientRect;
import static com.gtnhrts.ui.glass.LiquidGlassRenderer.drawRoundedOutline;
import static com.gtnhrts.ui.glass.LiquidGlassRenderer.drawRoundedRect;
import static com.gtnhrts.ui.theme.RtsTheme.blendColor;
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
        var panel = theme.getPanelTheme().getTheme();
        var button = theme.getButtonTheme().getTheme();
        var hover = theme.getButtonTheme().getHoverTheme();
        lastPalette = new Palette(panel.getColor(), button.getColor(), hover.getColor(),
                panel.getTextColor(), panel.getIconColor(), button.getIconColor(), hover.getIconColor(),
                theme.getTextFieldTheme().getTheme().getColor(), theme.getToggleButtonTheme().getTheme().getColor(),
                theme.getScrollbarTheme().getTheme().getColor(), base.dark);
        lastBase = base;
        lastTheme = theme;
        return lastPalette;
    }

    public static void window(Palette p, double x, double y, double w, double h, double header) {
        if (w < 12 || h < 12) return;
        drawRoundedGradientRect(x, y, w, h, 8, blendColor(p.border, p.ink, .42f), p.border);
        drawRoundedGradientRect(x + 1, y + 1, w - 2, h - 2, 7, blendColor(p.bg, p.nav, .22f), p.bg);
        double bar = Math.min(h - 2, Math.max(0, header));
        drawGrain(x + 4, y + Math.max(4, bar), w - 8, h - Math.max(4, bar) - 4,
                withAlpha(p.ink, p.dark ? .032f : .024f));
        if (bar > 4) {
            drawRoundedGradientRect(x + 1, y + 1, w - 2, bar - 1, 6,
                    blendColor(p.nav, 0xFFFFFFFF, p.dark ? .07f : .32f), p.nav);
            drawGrain(x + 5, y + 2, w - 10, bar - 3, withAlpha(p.ink, .06f));
            drawRoundedRect(x + 7, y + 1, w - 14, 1, 0, withAlpha(0xFFFFFFFF, .17f));
            drawRoundedRect(x + 1, y + bar - 1, w - 2, 1, 0, p.border);
        }
        rim(p, x, y, w, h, 8, 3);
    }

    public static void surface(Palette p, double x, double y, double w, double h, boolean accent) {
        if (w <= 0 || h <= 0) return;
        int fill = accent ? blendColor(p.surface, p.accent, .12f) : p.surface;
        drawRoundedGradientRect(x, y, w, h, 5, blendColor(fill, p.ink, .025f), fill);
        drawGrain(x + 3, y + 3, w - 6, h - 6, withAlpha(p.ink, p.dark ? .035f : .024f));
    }

    /** Thin inset frame. Its bevel always stays inside the painted bounds. */
    public static void section(Palette p, double x, double y, double w, double h) {
        rim(p, x, y, w, h, 5, 1);
    }

    public static void panel(Palette p, double x, double y, double w, double h) {
        surface(p, x, y, w, h, false);
        section(p, x, y, w, h);
    }

    private static void rim(Palette p, double x, double y, double w, double h, int r, int depth) {
        if (w < 12 || h < 12) return;
        int light = withAlpha(p.dark ? 0xFFFFFFFF : p.ink, p.dark ? .12f : .10f);
        int shade = withAlpha(0xFF000000, p.dark ? .32f : .14f);
        int texture = withAlpha(p.ink, depth > 1 ? .23f : .14f);
        drawRoundedOutline(x, y, w, h, r, 1, p.border);
        drawRoundedRect(x + r, y + 1, w - r * 2, 1, 0, light);
        drawRoundedRect(x + 1, y + r, 1, h - r * 2, 0, light);
        drawRoundedRect(x + r, y + h - 2, w - r * 2, 1, 0, shade);
        drawRoundedRect(x + w - 2, y + r, 1, h - r * 2, 0, shade);
        drawGrain(x + r, y + 1, w - r * 2, depth, texture);
        drawGrain(x + r, y + h - depth - 1, w - r * 2, depth, texture);
        drawGrain(x + 1, y + r, depth, h - r * 2, texture);
        drawGrain(x + w - depth - 1, y + r, depth, h - r * 2, texture);
    }

    public static void primary(Palette p, double x, double y, double w, double h, boolean hover) {
        int fill = hover ? p.accentHover : p.accent;
        drawRoundedGradientRect(x, y, w, h, 4, blendColor(fill, 0xFFFFFFFF, .08f), blendColor(fill, 0xFF000000, .08f));
    }

    public static void outline(Palette p, double x, double y, double w, double h, boolean hover) {
        drawRoundedRect(x, y, w, h, 5, hover ? p.accent : p.border);
        drawRoundedRect(x + 1, y + 1, w - 2, h - 2, 4, hover ? p.hover : p.surface);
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
        drawRoundedRect(x, cy - 7.5, width, 15, 3, p.border);
        drawRoundedRect(x + 1, cy - 6.5, width - 2, 12, 2, p.surface);
        font.drawCentered(cap, x + width / 2, cy - font.height() / 2 - .5, p.ink);
        font.draw(font.trim(action, (float) (available - width - 4)), x + width + 4, cy - font.height() / 2, ink);
    }

    /** Recessed item slot. No extra grain draw call for the many small virtualised grid cells. */
    public static void tile(Palette p, double x, double y, double w, double h, boolean over, boolean selected) {
        int radius = Math.min(w, h) <= 22 ? 2 : w < 60 ? 3 : 5;
        int fill = over ? p.hover : selected ? blendColor(p.surface, p.accent, .15f) : p.surface;
        drawRoundedGradientRect(x, y, w, h, radius, blendColor(fill, 0xFF000000, p.dark ? .26f : .10f), fill);
        if (w > 60) drawGrain(x + 2, y + 2, w - 4, h - 4, withAlpha(p.ink, .045f));
        if (selected || over) drawRoundedOutline(x, y, w, h, radius, 1,
                selected ? p.accent : withAlpha(p.accent, .64f));
    }
}
