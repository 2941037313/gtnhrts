package com.gtnhrts.ui.planner;

import com.gtnhrts.building.topdown.client.input.overlay.LegacyGuiGraphics;
import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.kit.theme.ForgePalette;
import com.gtnhrts.ui.theme.RtsTheme.Palette;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.Gui;

/** 投影与规划面板跟随当前主题，GT 电压标签仍沿用游戏中的等级色。 */
public final class PlannerTheme {

    // 保留外部调用使用的旧常量。所有默认绘制方法都在调用时读取当前主题。

    public static final int INK          = ForgePalette.TEXT;
    public static final int MUTED        = ForgePalette.MUTED;

    public static final int FRAME        = ForgePalette.PANEL;
    public static final int RING         = ForgePalette.BORDER;
    public static final int HIGHLIGHT    = ForgePalette.EDGE;
    public static final int SHADOW       = ForgePalette.SHADOW;

    public static final int TILE         = ForgePalette.RAISED;
    public static final int TILE_EDGE    = ForgePalette.WELL;
    public static final int TILE_HI      = ForgePalette.BORDER;

    public static final int KEY          = ForgePalette.RAISED;
    public static final int KEY_HOVER    = ForgePalette.SELECTED_HOVER;
    public static final int KEY_EDGE     = ForgePalette.SHADOW;
    public static final int KEY_HI       = ForgePalette.BORDER;
    public static final int KEY_LO       = ForgePalette.WELL;

    public static final int NAMEBAR      = ForgePalette.TITLE;
    public static final int WELL         = ForgePalette.BORDER;
    public static final int PICTURE      = ForgePalette.WELL;
    public static final int CANVAS       = ForgePalette.CANVAS;
    public static final int CANVAS_DOT   = ForgePalette.RAISED;

    public static final int GOLD         = ForgePalette.GOLD;
    public static final int SELECTION    = ForgePalette.AQUA;
    public static final int OK_INK       = ForgePalette.TEAL;
    public static final int RED_INK      = ForgePalette.RED;
    public static final int AMBER_INK    = ForgePalette.AMBER;
    public static final int ENERGY       = ForgePalette.AMBER;
    public static final int SOURCE_INK   = ForgePalette.GOLD_HOVER;
    public static final int PRODUCT_INK  = ForgePalette.AMBER;

    public static final int SLOT_ITEM    = ForgePalette.SLOT;
    public static final int SLOT_ITEM_TL = ForgePalette.SHADOW;
    public static final int SLOT_ITEM_BR = ForgePalette.BRASS;
    public static final int SLOT_FLUID   = ForgePalette.ALT_SLOT;
    public static final int SLOT_FLUID_TL = ForgePalette.WELL;
    public static final int SLOT_FLUID_BR = ForgePalette.EDGE;

    // 用于 3D RTS 叠加层的半透明颜色变体
    public static final int SHELL_BG     = 0xF0211C19;
    public static final int TOPBAR_BG    = 0xE81F1008;
    public static final int HUD_BG       = 0xDC1B1513;

    // 各类操作采用暗底，供投影面板使用浅色标签。
    public static final int KEY_GREEN    = ForgePalette.TEAL_FILL;
    public static final int KEY_GREEN_HV = ForgePalette.TEAL_HOVER;
    public static final int KEY_RED      = ForgePalette.RED_FILL;
    public static final int KEY_RED_HV   = ForgePalette.RED_HOVER;
    public static final int KEY_GOLD     = ForgePalette.SELECTED;
    public static final int KEY_GOLD_HV  = ForgePalette.SELECTED_HOVER;
    public static final int KEY_CYAN     = ForgePalette.TEAL_FILL;
    public static final int KEY_CYAN_HV  = ForgePalette.TEAL_HOVER;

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

    // ======================== GTNH Planner 核心绘制图元 ========================

    /** 绘制带高光和阴影的卡片外框。 */
    public static void drawCardFrame(int x, int y, int w, int h) {
        CommanderSkin.panel(CommanderSkin.palette(), x, y, w, h);
    }

    public static void drawCardFrame(int x, int y, int w, int h, int fill, int outerRim, int topLeft, int bottomRight) {
        if (w <= 2 || h <= 2) return;
        Gui.drawRect(x, y, x + w, y + h, outerRim);
        Gui.drawRect(x + 1, y + 1, x + w - 1, y + h - 1, fill);
        // 内部 1px 斜角：上方与左侧高光，下方与右侧暗部
        Gui.drawRect(x + 1, y + 1, x + w - 1, y + 2, topLeft);
        Gui.drawRect(x + 1, y + 1, x + 2, y + h - 1, topLeft);
        Gui.drawRect(x + 1, y + h - 2, x + w - 1, y + h - 1, bottomRight);
        Gui.drawRect(x + w - 2, y + 1, x + w - 1, y + h - 1, bottomRight);
    }

    /** 绘制左上暗、右下亮的内凹容器槽。 */
    public static void drawWell(int x, int y, int w, int h) {
        var p = CommanderSkin.palette();
        drawWell(x, y, w, h, p.well(), p.bevelDark(), p.bevelLight());
    }

    public static void drawWell(int x, int y, int w, int h, int fill, int topLeft, int bottomRight) {
        if (w <= 2 || h <= 2) return;
        Gui.drawRect(x, y, x + w, y + h, fill);
        Gui.drawRect(x, y, x + w, y + 1, topLeft);
        Gui.drawRect(x, y, x + 1, y + h, topLeft);
        Gui.drawRect(x, y + h - 1, x + w, y + h, bottomRight);
        Gui.drawRect(x + w - 1, y, x + w, y + h, bottomRight);
    }

    /** 绘制边缘清晰且带可选选中强调条的 GTNH Planner 内部行/卡片。 */
    public static void drawTile(int x, int y, int w, int h, boolean selected, boolean hovered, int accentBar) {
        if (w <= 2 || h <= 2) return;
        CommanderSkin.tile(CommanderSkin.palette(), x, y, w, h, hovered, selected);
        if (selected && accentBar != 0) {
            Gui.drawRect(x + 1, y + 1, x + 3, y + h - 1, accentBar);
        }
    }

    /** 绘制按钮及底部激活标记。 */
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
        var p = CommanderSkin.palette();
        if (active) CommanderSkin.primary(p, x, y, w, h, hovered);
        else CommanderSkin.outline(p, x, y, w, h, hovered);
    }

    /** 保持原有的 18×18 物品槽大小。 */
    public static void drawItemSlot(int x, int y) {
        CommanderSkin.inventorySlot(CommanderSkin.palette(), x, y, 18, 18, false, false, false);
    }

    public static void drawItemSlot(LegacyGuiGraphics g, int x, int y) {
        drawItemSlot(x, y);
    }

    /** 绘制点阵流程图画布（随 panX/panY/zoom 平移缩放）。 */
    public static void drawDottedCanvas(int x, int y, int w, int h, double panX, double panY, float zoom) {
        var p = CommanderSkin.palette();
        int dot = p.gridDot() != 0 ? p.gridDot() : p.trmHairline();
        Gui.drawRect(x, y, x + w, y + h, p.well());
        int step = Math.max(8, Math.round(14.0F * Math.max(0.55F, Math.min(1.8F, zoom))));
        int offX = Math.floorMod((int) Math.round(panX), step);
        int offY = Math.floorMod((int) Math.round(panY), step);
        for (int gx = x + offX; gx < x + w - 1; gx += step) {
            for (int gy = y + offY; gy < y + h - 1; gy += step) {
                Gui.drawRect(gx, gy, gx + 1, gy + 1, dot);
            }
        }
        CommanderSkin.section(p, x, y, w, h);
    }

    /** 统一投影与快速建造窗口中的 5px 细滚动条。 */
    public static void drawScrollBar(int x, int y, int h, int scroll, int maxScroll, int visible, int total) {
        drawScrollBar(CommanderSkin.palette(), x, y, h, scroll, maxScroll, visible, total, false);
    }

    public static void drawScrollBar(Palette palette, int x, int y, int h, int scroll, int maxScroll,
                                     int visible, int total, boolean hovered) {
        if (maxScroll <= 0 || h < 16 || total <= 0) return;
        CommanderSkin.scrollbar(palette, x, y, SCROLLBAR_W, h, scroll / (double) maxScroll,
                Math.max(12d / h, visible / (double) total), hovered);
    }

    /** 绘制官方 GTNH Planner 彩色电压等级标签（如 LV/MV/HV/EV/IV）并返回其像素宽度。 */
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
        var p = CommanderSkin.palette();
        return drawChip(font, tierName, p.surface, p.border, p.ink, x, y);
    }

    /** 绘制紧凑的 11px 高彩色徽章标签并返回其总像素宽度。 */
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

    // LegacyGuiGraphics 重载方法（供使用 LegacyGuiGraphics 的面板调用）
    public static void drawWell(LegacyGuiGraphics g, int x, int y, int w, int h) {
        drawWell(x, y, w, h);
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
