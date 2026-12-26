package com.gtnhrts.building.topdown.client.input.overlay;

import com.gtnhrts.ui.glass.CommanderSkin;
import com.gtnhrts.ui.glass.RtsIcons;
import com.gtnhrts.ui.glass.RtsIcons.Icon;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.record.CraftableEntry;
import com.gtnhrts.building.topdown.client.util.RtsClientUiUtil;
import com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore;
import com.gtnhrts.ui.kit.animation.SystemUiClock;
import com.gtnhrts.ui.kit.animation.UiBlink;
import com.gtnhrts.ui.kit.theme.BottomPanelCraftStyle;
import com.gtnhrts.ui.kit.theme.ContainerOverlayStyle;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.resources.I18n;
import net.minecraft.item.ItemStack;
import com.gtnhrts.building.topdown.platform.math.MathHelper;

import java.util.Arrays;
import java.util.List;

import static com.gtnhrts.building.topdown.client.input.RtsClientInputGate.*;
import static com.gtnhrts.building.topdown.client.input.overlay.OverlayLayoutHelper.*;

public final class OverlayRenderer {
    private OverlayRenderer() {
    }

    // =========================================================================
    //  可合成项面板
    // =========================================================================

    public static void renderOverlayCraftablesPanel(
            LegacyGuiGraphics g,
            FontRenderer font,
            double mouseX,
            double mouseY,
            OverlayLayout layout,
            ClientRtsController controller) {
        var skin = CommanderSkin.palette();
        String header = com.gtnhrts.client.RtsI18n.zhEn("合成","Craft");
        g.drawString(font,trimToWidth(font,header,Math.max(8,layout.craftPanelW()-16)),
                layout.craftPanelX()+5,layout.craftPanelY()+4,skin.ink,false);
        RtsIcons.draw(layout.craftCollapsed() ? Icon.CHEVRON_DOWN : Icon.CHEVRON_UP,
                layout.craftPanelX()+layout.craftPanelW()-7,layout.craftPanelY()+8,10,skin.trmAccentText());
        if (layout.craftCollapsed()) return;

        CommanderSkin.inputBox(skin,layout.craftSearchX(),layout.craftSearchY(),layout.craftSearchW(),CRAFT_SEARCH_H,
                inside(mouseX,mouseY,layout.craftSearchX(),layout.craftSearchY(),layout.craftSearchW(),CRAFT_SEARCH_H),
                overlayCraftSearchFocused);
        String searchText = overlayCraftSearchDraft == null ? "" : overlayCraftSearchDraft;
        String display = trimToWidth(font, searchText, Math.max(10, layout.craftSearchW() - 5));
        g.drawString(font, display, layout.craftSearchX() + 2, layout.craftSearchY() + 2,
                skin.ink, false);
        if (overlayCraftSearchFocused) {
            int caretX = layout.craftSearchX() + 2 + font.getStringWidth(display) + 1;
            OverlayInputHandler.updateOverlayImeCandidateRect(
                    caretX, layout.craftSearchY(), layout.craftSearchW(), CRAFT_SEARCH_H, 1.0D);
            if (UiBlink.caretVisible(SystemUiClock.INSTANCE)) {
                g.fill(caretX, layout.craftSearchY() + 2, caretX + 1,
                        layout.craftSearchY() + CRAFT_SEARCH_H - 2,
                        skin.ink);
            }
        }

        boolean craftSearchDirty = OverlayInteraction.hasPendingOverlayCraftSearch();
        miniIcon(Icon.CHECK,layout.craftApplyX(),layout.craftSearchY(),CRAFT_APPLY_W,CRAFT_SEARCH_H,
                mouseX,mouseY,craftSearchDirty);
        drawMiniButton(g,font,layout.craftToggleX(),layout.craftSearchY(),CRAFT_TOGGLE_W,CRAFT_SEARCH_H,
                controller.isCraftablesShowUnavailable() ? com.gtnhrts.client.RtsI18n.zhEn("全部","All")
                        : com.gtnhrts.client.RtsI18n.zhEn("可合成","Ready"),mouseX,mouseY);

        List<CraftableEntry> entries = controller.getCraftableEntries();
        int maxScroll = OverlayInteraction.maxOverlayCraftScroll(controller, layout.craftVisibleRows());
        overlayCraftScroll = MathHelper.clamp(overlayCraftScroll, 0, maxScroll);
        int startIndex = overlayCraftScroll * CRAFT_COLS;

        for (int row = 0; row < layout.craftVisibleRows(); row++) {
            for (int col = 0; col < CRAFT_COLS; col++) {
                int index = startIndex + row * CRAFT_COLS + col;
                int slotX = layout.craftPanelX() + 4 + col * CRAFT_PITCH;
                int slotY = layout.craftGridY() + row * CRAFT_PITCH;
                boolean present = index < entries.size();
                CommanderSkin.backpackSlot(skin,slotX,slotY,CRAFT_SLOT,CRAFT_SLOT,
                        inside(mouseX,mouseY,slotX,slotY,CRAFT_SLOT,CRAFT_SLOT),false,false);
                if (!present) {
                    continue;
                }

                CraftableEntry entry = entries.get(index);
                g.renderItem(entry.stack(), slotX + 1, slotY + 1);
                if (entry.resultCount() > 1) {
                    drawSlotCountOverlay(g, font, slotX, slotY, CRAFT_SLOT,
                            RtsClientUiUtil.compactCount(entry.resultCount()),
                            BottomPanelCraftStyle.SLOT_COUNT);
                }
                if (!entry.craftable()) {
                    g.fill(slotX + 1, slotY + 1, slotX + CRAFT_SLOT - 1,
                            slotY + CRAFT_SLOT - 1,
                            BottomPanelCraftStyle.SLOT_UNAVAILABLE_OVERLAY.toArgb());
                }
                if (inside(mouseX, mouseY, slotX, slotY, CRAFT_SLOT, CRAFT_SLOT)) {
                    g.fill(slotX + 1, slotY + 1, slotX + CRAFT_SLOT - 1,
                            slotY + CRAFT_SLOT - 1,
                            BottomPanelCraftStyle.SLOT_HOVER_OVERLAY.toArgb());
                }
            }
        }
    }

    // =========================================================================
    //  信息按钮
    // =========================================================================

    public static void renderOverlayInfoButton(LegacyGuiGraphics g, FontRenderer font, OverlayLayout layout, double mouseX, double mouseY) {
        miniIcon(Icon.INFO,layout.infoX(),layout.controlsY(),OVERLAY_BOTTOM_SMALL_W,OVERLAY_BOTTOM_BUTTON_H,
                mouseX,mouseY,overlayInfoOpen);
    }

    // =========================================================================
    //  Shift 导入按钮
    // =========================================================================

    public static void renderOverlayShiftImportButton(LegacyGuiGraphics g, FontRenderer font, OverlayLayout layout, double mouseX, double mouseY) {
        boolean enabled = RtsClientUiStateStore.isOverlayShiftImportEnabled();
        boolean hovered = inside(mouseX, mouseY, layout.shiftImportX(), layout.returnY(), layout.shiftImportW(), SLOT_SIZE);
        var skin = CommanderSkin.palette();
        CommanderSkin.tile(skin,layout.shiftImportX(),layout.returnY(),layout.shiftImportW(),SLOT_SIZE,hovered,enabled);
        g.drawCenteredString(font,
                I18n.format("screen.rtsbuilding.overlay.shift_import_button"),
                layout.shiftImportX() + layout.shiftImportW() / 2,
                layout.returnY() + 4,
                skin.ink);
    }

    // =========================================================================
    //  底部控制栏（关闭 / 折叠）
    // =========================================================================

    public static void renderOverlayBottomControls(
            LegacyGuiGraphics g,
            FontRenderer font,
            OverlayLayout layout, double mouseX, double mouseY) {
        drawMiniButton(g, font, layout.closeX(), layout.controlsY(), OVERLAY_CLOSE_W, OVERLAY_BOTTOM_BUTTON_H,
                I18n.format("screen.rtsbuilding.overlay.close_button"),mouseX,mouseY);
        String collapseLabel = I18n.format(layout.overlayCollapsed()
                ? "screen.rtsbuilding.overlay.expand_button"
                : "screen.rtsbuilding.overlay.collapse_button");
        drawMiniButton(g, font, layout.collapseX(), layout.controlsY(), OVERLAY_COLLAPSE_W, OVERLAY_BOTTOM_BUTTON_H,
                collapseLabel,mouseX,mouseY);
    }

    // =========================================================================
    //  刷新按钮
    // =========================================================================

    public static void renderOverlayRefreshButton(
            LegacyGuiGraphics g,
            FontRenderer font,
            OverlayLayout layout,
            double mouseX,
            double mouseY,
            ClientRtsController controller) {
        miniIcon(controller.isStorageScanRunning() ? Icon.CLOCK : Icon.REFRESH,
                layout.refreshX(),layout.controlsY(),OVERLAY_BOTTOM_SMALL_W,OVERLAY_BOTTOM_BUTTON_H,
                mouseX,mouseY,controller.isStorageScanRunning() || controller.isStorageViewDirty());
    }

    // =========================================================================
    //  信息面板
    // =========================================================================

    public static List<String> overlayInfoLines() {
        return Arrays.asList(
                I18n.format("screen.rtsbuilding.overlay.help.move"),
                I18n.format("screen.rtsbuilding.overlay.help.sort"),
                I18n.format("screen.rtsbuilding.overlay.help.direction"),
                I18n.format("screen.rtsbuilding.overlay.help.search"),
                I18n.format("screen.rtsbuilding.overlay.help.page"),
                I18n.format("screen.rtsbuilding.overlay.help.refresh"),
                I18n.format("screen.rtsbuilding.overlay.help.quick_slots"),
                I18n.format("screen.rtsbuilding.overlay.help.return"),
                I18n.format("screen.rtsbuilding.overlay.help.craft"),
                I18n.format("screen.rtsbuilding.overlay.help.craft_item"),
                I18n.format("screen.rtsbuilding.overlay.help.shift_drag"),
                I18n.format("screen.rtsbuilding.overlay.help.tooltip"));
    }

    public static OverlayInfoRect resolveOverlayInfoRect(FontRenderer font, OverlayLayout layout) {
        List<String> lines = overlayInfoLines();
        int panelW = OVERLAY_INFO_PANEL_W;
        int bodyH = 0;
        for (String line : lines) {
            bodyH += Math.max(1, font.listFormattedStringToWidth(line, panelW - 12).size()) * 9;
        }
        int panelH = OVERLAY_INFO_TITLE_H + bodyH + 12;
        int sw = layout.screenW();
        int sh = layout.screenH();
        int x = MathHelper.clamp(layout.storagePanelX() + STORAGE_PANEL_W - panelW, 4, Math.max(4, sw - panelW - 4));
        int y = layout.panelY() + layout.panelH() + 4;
        if (y + panelH > sh - 4) {
            y = layout.panelY() - panelH - 4;
        }
        y = MathHelper.clamp(y, 4, Math.max(4, sh - panelH - 4));
        int closeX = x + panelW - OVERLAY_INFO_CLOSE_SIZE - 4;
        int closeY = y + 3;
        return new OverlayInfoRect(x, y, panelW, panelH, closeX, closeY);
    }

    public static void renderOverlayInfoPanel(LegacyGuiGraphics g, FontRenderer font, OverlayLayout layout) {
        OverlayInfoRect rect = resolveOverlayInfoRect(font, layout);
        List<String> lines = overlayInfoLines();

        var skin = CommanderSkin.palette();
        CommanderSkin.dialog(skin,rect.x(),rect.y(),rect.w(),rect.h(),OVERLAY_INFO_TITLE_H,false);
        g.drawString(font, I18n.format("screen.rtsbuilding.overlay.help.title"),
                rect.x()+7,rect.y()+5,skin.ink,false);
        RtsIcons.draw(Icon.CLOSE,rect.closeX()+OVERLAY_INFO_CLOSE_SIZE/2d,
                rect.closeY()+OVERLAY_INFO_CLOSE_SIZE/2d,10,skin.ink);

        int textY = rect.y() + OVERLAY_INFO_TITLE_H + 5;
        for (String line : lines) {
            for (String splitLine : font.listFormattedStringToWidth(line, rect.w() - 12)) {
                g.drawString(font, splitLine, rect.x() + 6, textY,
                        skin.ink, false);
                textY += 9;
            }
        }
    }

    // =========================================================================
    //  快捷栏渲染
    // =========================================================================

    public static void renderQuickbar(LegacyGuiGraphics g, FontRenderer font, int x, int y) {
        ClientRtsController controller = ClientRtsController.get();
        for (int i = 0; i < QUICKBAR_SLOTS; i++) {
            int cx = x + i * SLOT_PITCH;
            int cy = y;
            ItemStack preview = controller.getQuickSlotPreview(i);
            String itemId = controller.getQuickSlotItemId(i);
            boolean filled = itemId != null && !itemId.trim().isEmpty();
            CommanderSkin.backpackSlot(CommanderSkin.palette(),cx,cy,SLOT_SIZE,SLOT_SIZE,
                    false,filled && itemId.equals(controller.getSelectedItemId()),false);
            if (!com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(preview)) {
                g.renderItem(preview, cx + 1, cy + 1);
                drawSlotCountOverlay(g, font, cx, cy, SLOT_SIZE,
                        RtsClientUiUtil.compactCount(
                                OverlayInteraction.resolvePinnedItemCount(itemId)),
                        ContainerOverlayStyle.STORAGE_COUNT);
            } else {
                g.drawCenteredString(font, Integer.toString(i + 1),
                        cx + SLOT_SIZE / 2, cy + 5,
                        CommanderSkin.palette().muted);
            }
        }
    }
}
