package com.gtnhrts.ui.screen;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.nei.NeiBridge;
import com.gtnhrts.ui.glass.LiquidGlassRenderer;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsTrueTypeFont;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.theme.RtsTheme;
import net.minecraft.client.gui.inventory.GuiContainer;

/**
 * Shared Hi-DPI TRM-UI skin renderer for GTNH 2.9.0 NEI's Left Bookmark Panel, Right Item Grid,
 * Bottom Search Bar, Top/Bottom Pagination, and Quantity controls.
 *
 * <p>Used identically by BOTH {@link LiquidCommanderScreen} (Main Console) and
 * {@link Builder3DHud} (3D Spatial Builder) with zero modification to the NEI JAR and
 * 100% live NEI hitboxes/tooltips.</p>
 */
public final class TrNeiSkinRenderer {

    private TrNeiSkinRenderer() {}

    /**
     * Renders TRM-UI dock frames and skinned NEI controls inside an active {@link UiScaleFrame} pass.
     *
     * @param screen         active {@link GuiContainer} ({@link LiquidCommanderScreen} or {@code BuilderScreen})
     * @param centerLeftCss  left boundary of center workspace in Hi-DPI CSS pixels
     * @param centerRightCss right boundary of center workspace in Hi-DPI CSS pixels
     * @param pal            resolved TRM Dark/Light palette
     * @param theme          active theme definition
     * @param neiOverlay     snapshot returned by {@link NeiBridge#prepareCommanderRender(GuiContainer, int, int)}
     */
    public static void render(GuiContainer screen, int centerLeftCss, int centerRightCss,
                              RtsTheme.Palette pal, RtsTheme.ThemeDef theme,
                              NeiBridge.NeiCommanderOverlayData neiOverlay) {
        if (screen == null || !NeiBridge.isCommanderNeiActive()) return;

        int vw = UiScaleFrame.widthInt();
        int vh = UiScaleFrame.heightInt();
        float dockAlpha = theme.trueGlass ? RtsTheme.mpRootFactor(RtsConfig.uiGlassTintStrength) : 0.88f;

        // 1. Left NEI Bookmark Panel TRM-UI Dock (full symmetrical height, zero stone/planner buttons)
        int[] bm = NeiBridge.getBookmarkPanelBounds();
        int lx, ly, lw, lh;
        if (bm != null) {
            lx = Math.max(4, UiScaleFrame.fromMcGuiX(bm[0], screen.width) - 4);
            ly = 4;
            int lr = Math.min(centerLeftCss - 8, UiScaleFrame.fromMcGuiX(bm[0] + bm[2], screen.width) + 4);
            int lb = vh - 4;
            lw = lr - lx;
            lh = lb - ly;
        } else {
            lx = 6;
            ly = 4;
            lw = centerLeftCss - 16;
            lh = vh - 8;
        }
        if (lw >= 64 && lh >= 120) {
            LiquidGlassRenderer.drawGlassSurface(lx, ly, lw, lh, 14.0, pal.trmShellBg(), dockAlpha, true, false);
            if (!theme.trueGlass && lw >= 84 && lh >= 160) {
                LiquidGlassRenderer.drawRoundedRect(lx + 6, ly + 8, lw - 12, lh - 16, 10.0, pal.trmWorkspaceBg());
            }
            if (NeiBridge.getBookmarkCount() == 0 && !NeiBridge.isItemHovered(screen)) {
                RtsTrueTypeFont fHead = RtsTrueTypeFont.bold(12.5f);
                RtsTrueTypeFont fTip = RtsTrueTypeFont.regular(11.0f);
                int cx = lx + lw / 2;
                int cy = ly + 28;
                int headCol = theme.trueGlass ? 0xE6F2FAFF : pal.ink;
                int tipCol = theme.trueGlass ? 0xC8DCEBFF : pal.muted;
                String bmTitle = RtsI18n.zhEn("NEI 书签栏", "NEI Bookmarks");
                String bmTip1 = RtsI18n.zhEn("悬停物品按 [A] 收藏", "Hover & press [A] to bookmark");
                String bmTip2 = RtsI18n.zhEn("左键选择 · 右键配方", "L-Click Select · R-Click Usage");
                if (theme.trueGlass) {
                    fHead.drawCenteredShadow(bmTitle, cx, cy, headCol);
                    fTip.drawCenteredShadow(bmTip1, cx, cy + 20, tipCol);
                    fTip.drawCenteredShadow(bmTip2, cx, cy + 38, tipCol);
                } else {
                    fHead.drawCentered(bmTitle, cx, cy, headCol);
                    fTip.drawCentered(bmTip1, cx, cy + 20, tipCol);
                    fTip.drawCentered(bmTip2, cx, cy + 38, tipCol);
                }
            }
        }

        // 2. Right NEI Item Grid Dock — TRM-UI shell + inset workspace well
        int[] ip = NeiBridge.getItemPanelBounds();
        if (ip != null) {
            int rx = Math.max(centerRightCss + 8, UiScaleFrame.fromMcGuiX(ip[0], screen.width) - 5);
            int rr = Math.min(vw - 4, UiScaleFrame.fromMcGuiX(ip[0] + ip[2], screen.width) + 5);
            if (neiOverlay != null) {
                for (NeiBridge.NeiButtonSnapshot btn : neiOverlay.buttons) {
                    int bvx = UiScaleFrame.fromMcGuiX(btn.x, screen.width);
                    if (bvx >= centerRightCss) {
                        int bvr = UiScaleFrame.fromMcGuiX(btn.x + btn.w, screen.width);
                        rx = Math.max(centerRightCss + 8, Math.min(rx, bvx - 4));
                        rr = Math.min(vw - 4, Math.max(rr, bvr + 4));
                    }
                }
            }
            int ry = 4;
            int rb = vh - 4;
            int rw = rr - rx;
            int rh = rb - ry;
            if (rw >= 64 && rh >= 120) {
                LiquidGlassRenderer.drawGlassSurface(rx, ry, rw, rh, 14.0, pal.trmShellBg(), dockAlpha, true, false);
                if (!theme.trueGlass && rw >= 84 && rh >= 160) {
                    int wellY = Math.max(ry + 38, UiScaleFrame.fromMcGuiY(ip[1], screen.height) - 2);
                    int wellB = Math.min(rb - 38, UiScaleFrame.fromMcGuiY(ip[1] + ip[3], screen.height) + 2);
                    if (wellB - wellY >= 40) {
                        LiquidGlassRenderer.drawRoundedRect(rx + 6, wellY, rw - 12, wellB - wellY, 10.0, pal.trmWorkspaceBg());
                    }
                }
            }
        }

        if (neiOverlay == null) return;

        // 3. Bottom-Center NEI Search Bar rendered as a clean TRM-UI rounded pill
        if (neiOverlay.searchField != null) {
            renderSkinnedNeiSearchField(screen, neiOverlay.searchField, pal, theme, dockAlpha, vh);
        }

        // 4. Quantity Field, Pagination < > 组 - + Buttons, and Page Labels
        if (neiOverlay.quantityField != null) {
            renderSkinnedNeiQuantityField(screen, neiOverlay.quantityField, pal, theme);
        }
        for (NeiBridge.NeiButtonSnapshot btn : neiOverlay.buttons) {
            renderSkinnedNeiButton(screen, btn, pal, theme);
        }
        for (NeiBridge.NeiLabelSnapshot lbl : neiOverlay.labels) {
            renderSkinnedNeiLabel(screen, lbl, pal, theme);
        }
    }

    private static void renderSkinnedNeiSearchField(GuiContainer screen, NeiBridge.NeiFieldSnapshot sf,
                                                    RtsTheme.Palette pal, RtsTheme.ThemeDef theme,
                                                    float dockAlpha, int vh) {
        int rawX = UiScaleFrame.fromMcGuiX(sf.x, screen.width);
        int rawY = UiScaleFrame.fromMcGuiY(sf.y, screen.height);
        int rawW = Math.max(96, UiScaleFrame.fromMcGuiX(sf.x + sf.w, screen.width) - rawX);
        int rawH = Math.max(28, UiScaleFrame.fromMcGuiY(sf.y + sf.h, screen.height) - rawY);
        int vInset = rawH >= 36 ? 2 : 0;
        int sx = rawX;
        int sy = rawY + vInset;
        int sw = rawW;
        int sh = Math.max(28, rawH - vInset * 2);
        if (sy + sh > vh - 4) {
            sy = Math.max(4, vh - sh - 4);
        }
        double rad = theme.trueGlass ? (sh * 0.5) : 8.0;

        LiquidGlassRenderer.drawGlassSurface(sx, sy, sw, sh, rad, theme.trueGlass ? pal.bg : pal.trmShellBg(),
                theme.trueGlass ? Math.min(0.32f, dockAlpha + 0.04f) : 1.0f, true, false);

        float washed = RtsTheme.mpInteriorFactor(RtsConfig.uiGlassTintStrength);
        int innerFill, borderCol;
        float borderW;
        if (sf.inventorySearchMode) {
            innerFill = pal.trmWarnSoft();
            borderCol = 0xF0FF9500;
            borderW = 1.6f;
        } else if (sf.focused) {
            innerFill = theme.trueGlass ? RtsTheme.withAlpha(pal.input, Math.min(0.30f, washed + 0.14f)) : pal.trmWorkspaceBg();
            borderCol = pal.accent;
            borderW = 1.4f;
        } else if (sf.hovered) {
            innerFill = theme.trueGlass ? RtsTheme.withAlpha(pal.hover, Math.min(0.24f, washed + 0.08f)) : pal.trmInkHover();
            borderCol = pal.trmFocusLine();
            borderW = 1.0f;
        } else {
            innerFill = theme.trueGlass ? RtsTheme.withAlpha(pal.input, Math.min(0.18f, washed + 0.03f)) : 0;
            borderCol = pal.trmLine();
            borderW = 0.9f;
        }
        LiquidGlassRenderer.drawSdfPanel(sx, sy, sw, sh, rad, innerFill, innerFill, borderCol, borderW, 0f, 0f, 0f, 0.0f, -1f);

        int iconCol = sf.inventorySearchMode ? pal.trmWarn()
                : (sf.focused ? pal.accent : (theme.trueGlass ? 0xE6EEF8FF : pal.muted));
        RtsIcons.draw(RtsIcons.Icon.SEARCH, sx + 16.5, sy + sh * 0.5, Math.min(13.5, sh * 0.42), iconCol);

        double rightReserve = 12.0;
        if (sf.inventorySearchMode && sw >= 170) {
            RtsTrueTypeFont fBadge = RtsTrueTypeFont.bold(10.5f);
            String tag = RtsI18n.zhEn("背包高亮", "Inv Highlight");
            int bw = (int) Math.ceil(fBadge.width(tag)) + 12;
            int bh = Math.min(20, sh - 8);
            int bx = sx + sw - bw - 8;
            int by = sy + (sh - bh) / 2;
            LiquidGlassRenderer.drawSdfPanel(bx, by, bw, bh, bh * 0.5,
                    pal.trmWarnSoft(), pal.trmWarnSoft(), pal.trmWarn(), 0.9f, 0f, 0f, 0f, 0f, -1f);
            fBadge.drawCentered(tag, bx + bw * 0.5, by + (bh - fBadge.height()) * 0.5, pal.trmWarn());
            rightReserve = bw + 16.0;
        }

        double textX = sx + 30.0;
        double maxW = Math.max(24.0, sw - 30.0 - rightReserve);
        RtsTrueTypeFont font = RtsTrueTypeFont.regular(13.0f);
        double ty = sy + (sh - font.height()) * 0.5;
        boolean empty = sf.text.isEmpty();

        if (empty && !sf.focused) {
            String ph = sf.placeholder.isEmpty() ? RtsI18n.zhEn("搜索 NEI 物品...", "Search NEI items...") : sf.placeholder;
            String trimmed = font.trim(ph, (float) maxW);
            int phCol = theme.trueGlass ? 0xCCE2EFFC : RtsTheme.withAlpha(pal.muted, 0.80f);
            if (theme.trueGlass) {
                font.drawShadow(trimmed, textX, ty, phCol);
            } else {
                font.draw(trimmed, textX, ty, phCol);
            }
        } else {
            String raw = sf.text;
            int caretIndex = Math.max(0, Math.min(raw.length(), sf.cursorPos));
            long slice = font.computeVisibleSlice(raw, caretIndex, (float) maxW);
            int visStart = (int) (slice >>> 32);
            int visEnd = (int) slice;
            String shown = (visStart == 0 && visEnd == raw.length())
                    ? raw
                    : raw.substring(visStart, visEnd);
            int txtCol = sf.noResults ? pal.trmDanger() : pal.ink;
            if (!shown.isEmpty()) {
                if (theme.trueGlass) {
                    font.drawShadow(shown, textX, ty, txtCol);
                } else {
                    font.draw(shown, textX, ty, txtCol);
                }
            }
            if (sf.focused && ((System.currentTimeMillis() / 520L) % 2L == 0L)) {
                int clampedCaret = Math.max(visStart, Math.min(visEnd, caretIndex));
                double cx = textX + font.widthRange(raw, visStart, clampedCaret) + 1.0;
                if (cx < sx + sw - rightReserve + 2.0) {
                    LiquidGlassRenderer.drawRoundedRect(cx, sy + 7.0, 1.6, Math.max(12.0, sh - 14.0), 0.8,
                            sf.inventorySearchMode ? pal.trmWarn() : pal.accent);
                }
            }
        }
    }

    private static void renderSkinnedNeiQuantityField(GuiContainer screen, NeiBridge.NeiFieldSnapshot qf,
                                                      RtsTheme.Palette pal, RtsTheme.ThemeDef theme) {
        double rawX = UiScaleFrame.fromMcGuiX(qf.x, screen.width);
        double rawY = UiScaleFrame.fromMcGuiY(qf.y, screen.height);
        double rawW = UiScaleFrame.fromMcGuiX(qf.x + qf.w, screen.width) - rawX;
        double rawH = UiScaleFrame.fromMcGuiY(qf.y + qf.h, screen.height) - rawY;
        double vInset = rawH >= 36.0 ? 2.5 : 1.5;
        double qx = rawX + 2.0;
        double qy = rawY + vInset;
        double qw = Math.max(24.0, rawW - 4.0);
        double qh = Math.max(22.0, rawH - vInset * 2.0);
        double rad = Math.min(8.0, qh * 0.34);

        int bgCol = theme.trueGlass ? RtsTheme.withAlpha(pal.input, qf.focused ? 0.32f : 0.22f) : pal.trmWorkspaceBg();
        int borderCol = qf.focused ? pal.accent : (qf.hovered ? pal.trmFocusLine() : pal.trmLine());
        LiquidGlassRenderer.drawSdfPanel(qx, qy, qw, qh, rad, bgCol, bgCol, borderCol, qf.focused ? 1.35f : 0.9f, 0f, 0f, 0f, 0.0f, -1f);

        boolean empty = qf.text.isEmpty();
        RtsTrueTypeFont font = empty ? RtsTrueTypeFont.regular(12.0f) : RtsTrueTypeFont.mono(12.0f, true);
        String shown = empty ? (qf.focused ? "" : qf.placeholder) : qf.text;
        String trimmed = font.trim(shown, (float) Math.max(12.0, qw - 10.0));
        int col = empty ? (theme.trueGlass ? 0xD8E8F8FF : pal.muted) : pal.ink;
        double ty = qy + (qh - font.height()) * 0.5;
        if (!trimmed.isEmpty()) {
            if (theme.trueGlass) {
                font.drawCenteredShadow(trimmed, qx + qw * 0.5, ty, col);
            } else {
                font.drawCentered(trimmed, qx + qw * 0.5, ty, col);
            }
        }
        if (qf.focused && ((System.currentTimeMillis() / 520L) % 2L == 0L)) {
            double cx = qx + qw * 0.5 + (trimmed.isEmpty() ? 0.0 : font.width(trimmed) * 0.5 + 1.5);
            if (cx < qx + qw - 4.0) {
                LiquidGlassRenderer.drawRoundedRect(cx, qy + 5.5, 1.5, Math.max(10.0, qh - 11.0), 0.75, pal.accent);
            }
        }
    }

    private static void renderSkinnedNeiButton(GuiContainer screen, NeiBridge.NeiButtonSnapshot btn,
                                               RtsTheme.Palette pal, RtsTheme.ThemeDef theme) {
        double rawX = UiScaleFrame.fromMcGuiX(btn.x, screen.width);
        double rawY = UiScaleFrame.fromMcGuiY(btn.y, screen.height);
        double rawW = UiScaleFrame.fromMcGuiX(btn.x + btn.w, screen.width) - rawX;
        double rawH = UiScaleFrame.fromMcGuiY(btn.y + btn.h, screen.height) - rawY;
        double hInset = rawW >= 28.0 ? 2.0 : 1.5;
        double vInset = rawH >= 36.0 ? 2.5 : 1.5;
        double bx = rawX + hInset;
        double by = rawY + vInset;
        double bw = Math.max(18.0, rawW - hInset * 2.0);
        double bh = Math.max(18.0, rawH - vInset * 2.0);
        double rad = Math.min(8.0, Math.min(bw, bh) * 0.34);

        int bgCol, borderCol, fgCol;
        float bwStroke = 0.95f;
        if (btn.disabled) {
            bgCol = theme.trueGlass ? RtsTheme.withAlpha(pal.surface, 0.12f) : 0;
            borderCol = pal.trmHairline();
            fgCol = RtsTheme.withAlpha(pal.muted, 0.42f);
        } else if (btn.active) {
            bgCol = btn.hovered ? pal.accentHover : pal.accent;
            borderCol = 0;
            bwStroke = 0f;
            fgCol = pal.onAccent();
        } else if (btn.hovered) {
            bgCol = theme.trueGlass ? RtsTheme.withAlpha(pal.hover, 0.32f) : pal.trmInkHover();
            borderCol = pal.trmFocusLine();
            fgCol = pal.ink;
        } else {
            bgCol = theme.trueGlass ? RtsTheme.withAlpha(pal.surface, 0.22f) : 0;
            borderCol = pal.trmLine();
            fgCol = pal.ink;
        }

        LiquidGlassRenderer.drawSdfPanel(bx, by, bw, bh, rad, bgCol, bgCol, borderCol, bwStroke, 0f, 0f, 0f, 0f, -1f);

        double cx = bx + bw * 0.5;
        double cy = by + bh * 0.5;
        double icoSize = Math.min(13.0, Math.min(bw, bh) * 0.48);
        switch (btn.kind) {
            case PREV:
                RtsIcons.draw(RtsIcons.Icon.CHEVRON_LEFT, cx, cy, icoSize, fgCol);
                break;
            case NEXT:
                RtsIcons.draw(RtsIcons.Icon.CHEVRON_RIGHT, cx, cy, icoSize, fgCol);
                break;
            case MINUS:
                RtsIcons.draw(RtsIcons.Icon.MINUS, cx, cy, icoSize, fgCol);
                break;
            case PLUS:
                RtsIcons.draw(RtsIcons.Icon.PLUS, cx, cy, icoSize, fgCol);
                break;
            default: {
                String lbl = btn.label.isEmpty() ? (btn.kind == NeiBridge.NeiButtonKind.GROUPS ? "G" : "·") : btn.label;
                // Snap to pre-warmed font buckets (11.5f / 12.0f) so dynamic NEI button heights never spawn extra font atlases
                RtsTrueTypeFont f = RtsTrueTypeFont.bold(bh >= 25.0 ? 12.0f : 11.5f);
                String trimmed = f.trim(lbl, (float) Math.max(8.0, bw - 4.0));
                double ty = by + (bh - f.height()) * 0.5;
                if (theme.trueGlass && !btn.active) {
                    f.drawCenteredShadow(trimmed, cx, ty, fgCol);
                } else {
                    f.drawCentered(trimmed, cx, ty, fgCol);
                }
                break;
            }
        }
    }

    private static void renderSkinnedNeiLabel(GuiContainer screen, NeiBridge.NeiLabelSnapshot lbl,
                                              RtsTheme.Palette pal, RtsTheme.ThemeDef theme) {
        double cx = UiScaleFrame.fromMcGuiX(lbl.cx, screen.width);
        double cy = UiScaleFrame.fromMcGuiY(lbl.cy, screen.height);
        RtsTrueTypeFont font = RtsTrueTypeFont.mono(12.5f, true);
        int col = theme.trueGlass ? 0xF2F7FFFF : pal.ink;
        double ty = cy - font.height() * 0.5;
        if (theme.trueGlass) {
            font.drawCenteredShadow(lbl.text, cx, ty, col);
        } else {
            font.drawCentered(lbl.text, cx, ty, col);
        }
    }
}
