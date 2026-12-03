package com.gtnhrts.gui;

import com.rtsbuilding.rtsbuilding.client.input.overlay.LegacyGuiGraphics;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;

/**
 * Exact visual design tokens and drawing primitives cloned from GTNH Planner's {@code Hyb} theme
 * ({@code com.gtnhplanner.ui.theme.Hyb}): warm dark graphite-charcoal surfaces, crisp 1px outer
 * edges with raised top-left highlight / bottom-right shadow bevels, dark mechanical keys,
 * classic GT item slot wells, dotted obsidian canvas, warm gold active accents, cyan selection
 * highlights, slim 5px scrollbars, and official GT voltage tier chips.
 */
public final class PlannerTheme {

    // ======================== Exact GTNH Planner (Hyb) Palette ========================

    public static final int INK          = 0xFFE8E9EE;
    public static final int MUTED        = 0xFF9A9CA4;

    public static final int FRAME        = 0xFF3C3E45;
    public static final int RING         = 0xFF52545C;
    public static final int HIGHLIGHT    = 0xFF5A5C65;
    public static final int SHADOW       = 0xFF1D1F23;

    public static final int TILE         = 0xFF36383F;
    public static final int TILE_EDGE    = 0xFF25272C;
    public static final int TILE_HI      = 0xFF4E5058;

    public static final int KEY          = 0xFF26282D;
    public static final int KEY_HOVER    = 0xFF2D2F35;
    public static final int KEY_EDGE     = 0xFF111317;
    public static final int KEY_HI       = 0xFF4A4C54;
    public static final int KEY_LO       = 0xFF17191D;

    public static final int NAMEBAR      = 0xFF2D2F35;
    public static final int WELL         = 0xFF4A4C54;
    public static final int PICTURE      = 0xFF1A1C20;
    public static final int CANVAS       = 0xFF141414;
    public static final int CANVAS_DOT   = 0xFF26282D;

    public static final int GOLD         = 0xFFFFD257;
    public static final int SELECTION    = 0xFF22D3EE;
    public static final int OK_INK       = 0xFF5EE9B5;
    public static final int RED_INK      = 0xFFE05252;
    public static final int AMBER_INK    = 0xFFE0A63A;
    public static final int ENERGY       = 0xFFFCD34D;
    public static final int SOURCE_INK   = 0xFF78B6F4;
    public static final int PRODUCT_INK  = 0xFFF59A5C;

    public static final int SLOT_ITEM    = 0xFF8B8B8B;
    public static final int SLOT_ITEM_TL = 0xFF373737;
    public static final int SLOT_ITEM_BR = 0xFFFFFFFF;
    public static final int SLOT_FLUID   = 0xFF2B2B2B;
    public static final int SLOT_FLUID_TL = 0xFF151515;
    public static final int SLOT_FLUID_BR = 0xFF5A5A5A;

    // Translucent variants for 3D RTS overlays
    public static final int SHELL_BG     = 0xF02B2D33;
    public static final int TOPBAR_BG    = 0xE824262B;
    public static final int HUD_BG       = 0xDC222429;

    // Semantic button fills (muted industrial tints that match Hyb's charcoal aesthetic)
    public static final int KEY_GREEN    = 0xFF1F3C30;
    public static final int KEY_GREEN_HV = 0xFF295040;
    public static final int KEY_RED      = 0xFF422226;
    public static final int KEY_RED_HV   = 0xFF582C32;
    public static final int KEY_GOLD     = 0xFF3F3622;
    public static final int KEY_GOLD_HV  = 0xFF52462B;
    public static final int KEY_CYAN     = 0xFF1D3840;
    public static final int KEY_CYAN_HV  = 0xFF254A54;

    public static final int SCROLLBAR_W  = 5;

    private static final String[] TIER_NAMES = {
            "ULV", "LV", "MV", "HV", "EV", "IV", "LuV", "ZPM", "UV", "UHV", "UEV", "UIV", "UMV", "UXV", "MAX"
    };
    private static final int[] TIER_BG = {
            0xFFFF5555, 0xFF00AA00, 0xFFFFAA00, 0xFFFFFF55, 0xFF555555,
            0xFF5555FF, 0xFFFF55FF, 0xFF55FFFF, 0xFF00AAAA, 0xFFAA0000,
            0xFF00AA55, 0xFF0055AA, 0xFFAA55FF, 0xFFFF55AA, 0xFFE8E9EE
    };
    private static final int[] TIER_BORDER = {
            0xFF8C2F2F, 0xFF005E00, 0xFF8C5E00, 0xFF8C8C2F, 0xFF2F2F2F,
            0xFF2F2F8C, 0xFF8C2F8C, 0xFF2F8C8C, 0xFF005E5E, 0xFF5E0000,
            0xFF005E2F, 0xFF002F5E, 0xFF5E2F8C, 0xFF8C2F5E, 0xFF8C8E94
    };
    private static final int[] TIER_TEXT = {
            0xFFFFFFFF, 0xFFFFFFFF, 0xFF111111, 0xFF111111, 0xFFFFFFFF,
            0xFFFFFFFF, 0xFFFFFFFF, 0xFF111111, 0xFFFFFFFF, 0xFFFFFFFF,
            0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF, 0xFFFFFFFF, 0xFF111111
    };

    private PlannerTheme() {}

    // ======================== Core GTNH Planner Drawing Primitives ========================

    /** Draws GTNH Planner's signature raised graphite card frame (1px dark edge + RING/HIGHLIGHT/SHADOW bevel). */
    public static void drawCardFrame(int x, int y, int w, int h) {
        drawCardFrame(x, y, w, h, FRAME, RING, HIGHLIGHT, SHADOW);
    }

    public static void drawCardFrame(int x, int y, int w, int h, int fill, int outerRim, int topLeft, int bottomRight) {
        if (w <= 2 || h <= 2) return;
        Gui.drawRect(x, y, x + w, y + h, outerRim);
        Gui.drawRect(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        // Inner 1px bevel: top & left highlight, bottom & right shadow
        Gui.drawRect(x + 1, y + 1, x + w - 1, y + 2, topLeft);
        Gui.drawRect(x + 1, y + 1, x + 2, y + h - 1, topLeft);
        Gui.drawRect(x + 1, y + h - 2, x + w - 1, y + h - 1, bottomRight);
        Gui.drawRect(x + w - 2, y + 1, x + w - 1, y + h - 1, bottomRight);
    }

    /** Draws a recessed dark container well ({@code Hyb.well}: PICTURE interior, dark top-left, lighter bottom-right). */
    public static void drawWell(int x, int y, int w, int h) {
        drawWell(x, y, w, h, PICTURE, KEY_EDGE, WELL);
    }

    public static void drawWell(int x, int y, int w, int h, int fill, int topLeft, int bottomRight) {
        if (w <= 2 || h <= 2) return;
        Gui.drawRect(x, y, x + w, y + h, fill);
        Gui.drawRect(x, y, x + w, y + 1, topLeft);
        Gui.drawRect(x, y, x + 1, y + h, topLeft);
        Gui.drawRect(x, y + h - 1, x + w, y + h, bottomRight);
        Gui.drawRect(x + w - 1, y, x + w, y + h, bottomRight);
    }

    /** Draws a GTNH Planner inner tile row/card with crisp edge and optional selection accent bar. */
    public static void drawTile(int x, int y, int w, int h, boolean selected, boolean hovered, int accentBar) {
        if (w <= 2 || h <= 2) return;
        int fill = selected ? 0xFF3E424C : (hovered ? 0xFF3B3E47 : TILE);
        int edge = selected ? accentBar : TILE_EDGE;
        int hi = selected ? HIGHLIGHT : TILE_HI;
        Gui.drawRect(x, y, x + w, y + h, edge);
        Gui.drawRect(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        Gui.drawRect(x + 1, y + 1, x + w - 1, y + 2, hi);
        Gui.drawRect(x + 1, y + h - 2, x + w - 1, y + h - 1, SHADOW);
        if (selected && accentBar != 0) {
            Gui.drawRect(x + 1, y + 1, x + 3, y + h - 1, accentBar);
        }
    }

    /** Draws a GTNH Planner mechanical key button ({@code Hyb.KEY} bevel with optional active bottom accent). */
    public static void drawKey(int x, int y, int w, int h, int fill, int hi, int lo, int edge, int activeBar) {
        if (w <= 2 || h <= 2) return;
        Gui.drawRect(x, y, x + w, y + h, edge);
        Gui.drawRect(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        Gui.drawRect(x + 1, y + 1, x + w - 1, y + 2, hi);
        Gui.drawRect(x + 1, y + 1, x + 2, y + h - 1, hi);
        Gui.drawRect(x + 1, y + h - 2, x + w - 1, y + h - 1, lo);
        Gui.drawRect(x + w - 2, y + 1, x + w - 1, y + h - 1, lo);
        if (activeBar != 0) {
            Gui.drawRect(x + 2, y + h - 2, x + w - 2, y + h - 1, activeBar);
        }
    }

    public static void drawKey(int x, int y, int w, int h, boolean active, boolean hovered) {
        int fill = active ? TILE : (hovered ? KEY_HOVER : KEY);
        int hi = active ? HIGHLIGHT : (hovered ? RING : KEY_HI);
        int edge = active ? GOLD : (hovered ? RING : KEY_EDGE);
        drawKey(x, y, w, h, fill, hi, KEY_LO, edge, active ? GOLD : 0);
    }

    /** Draws classic 18x18 GT / GTNH Planner beveled item slot well. */
    public static void drawItemSlot(int x, int y) {
        drawWell(x, y, 18, 18, SLOT_ITEM, SLOT_ITEM_TL, SLOT_ITEM_BR);
    }

    public static void drawItemSlot(LegacyGuiGraphics g, int x, int y) {
        g.fill(x, y, x + 18, y + 18, SLOT_ITEM);
        g.fill(x, y, x + 18, y + 1, SLOT_ITEM_TL);
        g.fill(x, y, x + 1, y + 18, SLOT_ITEM_TL);
        g.fill(x, y + 17, x + 18, y + 18, SLOT_ITEM_BR);
        g.fill(x + 17, y, x + 18, y + 18, SLOT_ITEM_BR);
    }

    /** Draws GTNH Planner's iconic matte obsidian dotted flowchart canvas (pans with panX/panY/zoom). */
    public static void drawDottedCanvas(int x, int y, int w, int h, double panX, double panY, float zoom) {
        Gui.drawRect(x, y, x + w, y + h, CANVAS);
        int step = Math.max(8, Math.round(14.0F * Math.max(0.55F, Math.min(1.8F, zoom))));
        int offX = Math.floorMod((int) Math.round(panX), step);
        int offY = Math.floorMod((int) Math.round(panY), step);
        for (int gx = x + offX; gx < x + w - 1; gx += step) {
            for (int gy = y + offY; gy < y + h - 1; gy += step) {
                Gui.drawRect(gx, gy, gx + 1, gy + 1, CANVAS_DOT);
            }
        }
        // Subtle recessed inner border
        Gui.drawRect(x, y, x + w, y + 1, KEY_EDGE);
        Gui.drawRect(x, y, x + 1, y + h, KEY_EDGE);
        Gui.drawRect(x, y + h - 1, x + w, y + h, WELL);
        Gui.drawRect(x + w - 1, y, x + w, y + h, WELL);
    }

    /** Draws GTNH Planner's slim 5px scrollbar along the right edge of a list area. */
    public static void drawScrollBar(int x, int y, int h, int scroll, int maxScroll, int visible, int total) {
        if (maxScroll <= 0 || h < 16 || total <= 0) return;
        Gui.drawRect(x, y, x + SCROLLBAR_W, y + h, KEY_EDGE);
        Gui.drawRect(x + 1, y + 1, x + SCROLLBAR_W - 1, y + h - 1, PICTURE);
        int innerH = Math.max(8, h - 2);
        int thumbH = Math.max(12, Math.min(innerH, (int) Math.round(innerH * (visible / (double) total))));
        int trackSpan = Math.max(1, innerH - thumbH);
        int thumbY = y + 1 + (int) Math.round(trackSpan * (Math.max(0, Math.min(scroll, maxScroll)) / (double) maxScroll));
        Gui.drawRect(x + 1, thumbY, x + SCROLLBAR_W - 1, thumbY + thumbH, RING);
        Gui.drawRect(x + 1, thumbY, x + SCROLLBAR_W - 1, thumbY + 1, HIGHLIGHT);
    }

    /** Draws an official GTNH Planner colored voltage tier chip (e.g. LV/MV/HV/EV/IV) and returns its width. */
    public static int drawTierChip(FontRenderer font, int tierIdx, int x, int y) {
        int idx = Math.max(0, Math.min(TIER_NAMES.length - 1, tierIdx));
        return drawChip(font, TIER_NAMES[idx], TIER_BG[idx], TIER_BORDER[idx], TIER_TEXT[idx], x, y);
    }

    public static int drawTierChipByName(FontRenderer font, String tierName, int x, int y) {
        if (tierName == null || tierName.isEmpty()) return 0;
        for (int i = 0; i < TIER_NAMES.length; i++) {
            if (TIER_NAMES[i].equalsIgnoreCase(tierName.trim())) {
                return drawChip(font, TIER_NAMES[i], TIER_BG[i], TIER_BORDER[i], TIER_TEXT[i], x, y);
            }
        }
        return drawChip(font, tierName, KEY, RING, INK, x, y);
    }

    /** Draws a compact 11px tall colored badge chip and returns its total pixel width. */
    public static int drawChip(FontRenderer font, String text, int bg, int border, int textCol, int x, int y) {
        if (font == null || text == null || text.isEmpty()) return 0;
        int w = font.getStringWidth(text) + 6;
        int h = 11;
        Gui.drawRect(x, y, x + w, y + h, border);
        Gui.drawRect(x + 1, y + 1, x + w - 1, y + h - 1, bg);
        font.drawString(text, x + 3, y + 2, textCol);
        return w;
    }

    public static String tierName(int tierIdx) {
        if (tierIdx < 0 || tierIdx >= TIER_NAMES.length) return "T" + tierIdx;
        return TIER_NAMES[tierIdx];
    }

    // LegacyGuiGraphics overloads (for panels using LegacyGuiGraphics)
    public static void drawWell(LegacyGuiGraphics g, int x, int y, int w, int h) {
        g.fill(x, y, x + w, y + h, PICTURE);
        g.fill(x, y, x + w, y + 1, KEY_EDGE);
        g.fill(x, y, x + 1, y + h, KEY_EDGE);
        g.fill(x, y + h - 1, x + w, y + h, WELL);
        g.fill(x + w - 1, y, x + w, y + h, WELL);
    }

    public static void drawKey(LegacyGuiGraphics g, int x, int y, int w, int h,
                               int fill, int hi, int lo, int edge, int activeBar) {
        g.fill(x, y, x + w, y + h, edge);
        g.fill(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        g.fill(x + 1, y + 1, x + w - 1, y + 2, hi);
        g.fill(x + 1, y + 1, x + 2, y + h - 1, hi);
        g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, lo);
        g.fill(x + w - 2, y + 1, x + w - 1, y + h - 1, lo);
        if (activeBar != 0) {
            g.fill(x + 2, y + h - 2, x + w - 2, y + h - 1, activeBar);
        }
    }
}
