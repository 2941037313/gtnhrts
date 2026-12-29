package com.rtsforeman.legacy.building.topdown.client.input.overlay;

import com.rtsforeman.legacy.ui.screen.ImeFocusBridge;
import com.rtsforeman.legacy.building.topdown.BuildingModule;
import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.common.persist.RtsClientUiStateStore;
import net.minecraft.client.gui.GuiScreen;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import org.lwjgl.input.Mouse;

import static com.rtsforeman.legacy.building.topdown.client.input.RtsClientInputGate.*;
import static com.rtsforeman.legacy.building.topdown.client.input.overlay.OverlayLayoutHelper.*;

public final class OverlayInputHandler {
    private static final ImeFocusBridge OVERLAY_IME_BRIDGE = new ImeFocusBridge();

    private OverlayInputHandler() {
    }

    public static void syncOverlayImeFocus() {
        OVERLAY_IME_BRIDGE.setActive(overlaySearchFocused || overlayCraftSearchFocused);
    }

    public static void releaseOverlayImeFocus() {
        OVERLAY_IME_BRIDGE.release();
    }

    public static boolean isOverlayImeActive() {
        return OVERLAY_IME_BRIDGE.isActive();
    }

    public static void updateOverlayImeCandidateRect(int caretX, int inputY, int inputW, int inputH, double renderScale) {
        if (!OVERLAY_IME_BRIDGE.isActive()) return;
        double s = renderScale > 0.01D ? renderScale : 1.0D;
        OVERLAY_IME_BRIDGE.updateCandidateRectMcGui(
                (int) Math.round(caretX * s),
                (int) Math.round(inputY * s),
                Math.max(8, (int) Math.round(inputW * s)),
                Math.max(10, (int) Math.round(inputH * s)));
    }

    // =========================================================================
    //  搜索框焦点
    // =========================================================================

    public static void clearOverlaySearchFocus() {
        overlaySearchFocused = false;
        overlayCraftSearchFocused = false;
        syncOverlayImeFocus();
    }

    public static void setOverlaySearchFocused(boolean focused) {
        boolean changed = overlaySearchFocused != focused;
        overlaySearchFocused = focused;
        if (focused) {
            overlayCraftSearchFocused = false;
        }
        syncOverlayImeFocus();
        if (changed) {
            BuildingModule.LOGGER.info(
                    "[RTS-OVERLAY] side=C event=SEARCH_FOCUS target=STORAGE focused={}", focused);
        }
    }

    public static void setOverlayCraftSearchFocused(boolean focused) {
        boolean changed = overlayCraftSearchFocused != focused;
        overlayCraftSearchFocused = focused;
        if (focused) {
            overlaySearchFocused = false;
        }
        syncOverlayImeFocus();
        if (changed) {
            BuildingModule.LOGGER.info(
                    "[RTS-OVERLAY] side=C event=SEARCH_FOCUS target=CRAFT focused={}", focused);
        }
    }

    // =========================================================================
    //  同步辅助方法
    // =========================================================================

    public static void syncOverlaySearchDrafts(ClientRtsController controller) {
        if (!overlaySearchFocused) {
            overlaySearchDraft = controller.getStorageSearch();
        }
    }

    public static void requestOverlayBootstrap(GuiScreen screen, ClientRtsController controller) {
        if (overlayBootstrapRequested || controller == null) {
            return;
        }
        overlayBootstrapRequested = true;
        activeOverlayScreen = screen;
        endOverlayDrag();
        OverlayInteraction.endShiftImportDrag();
        clearOverlaySearchFocus();
        overlaySearchDraft = "";
        overlayCraftSearchDraft = "";
        overlayInfoOpen = false;
        overlayCraftScroll = 0;
        overlayLastCraftablesStorageRevision = controller.getStorageRevision();
        OVERLAY_CRAFT_DIALOG.close();
        if (!controller.getStorageSearch().isEmpty()) {
            controller.setStorageSearch("");
        } else {
            controller.refreshStoragePage();
        }
    }

    public static void syncOverlayCraftables(ClientRtsController controller) {
        if (overlayLastCraftablesStorageRevision != controller.getStorageRevision()) {
            overlayLastCraftablesStorageRevision = controller.getStorageRevision();
            overlayCraftScroll = 0;
            controller.requestCraftables();
        }
    }

    public static void appendSearchText(String raw, boolean craftSearch) {
        if (raw == null || raw.isEmpty()) {
            return;
        }
        String current = craftSearch ? overlayCraftSearchDraft : overlaySearchDraft;
        StringBuilder sb = new StringBuilder(current == null ? "" : current);
        for (int i = 0; i < raw.length() && sb.length() < OVERLAY_SEARCH_MAX; i++) {
            char ch = raw.charAt(i);
            if (Character.isISOControl(ch)) {
                continue;
            }
            sb.append(ch);
        }
        String next = sb.toString();
        if (craftSearch) {
            if (!next.equals(overlayCraftSearchDraft)) {
                overlayCraftSearchDraft = next;
            }
        } else if (!next.equals(overlaySearchDraft)) {
            overlaySearchDraft = next;
            ClientRtsController.get().setStorageSearch(overlaySearchDraft);
        }
    }

    public static void syncOverlayScreen(GuiScreen screen, ClientRtsController controller) {
        if (screen == activeOverlayScreen) {
            return;
        }
        activeOverlayScreen = screen;
        endOverlayDrag();
        OverlayInteraction.endShiftImportDrag();
        clearOverlaySearchFocus();
        overlaySearchDraft = "";
        overlayCraftSearchDraft = "";
        overlayInfoOpen = false;
        overlayCraftScroll = 0;
        overlayLastCraftablesStorageRevision = -1;
        OVERLAY_CRAFT_DIALOG.close();

        if (!controller.getStorageSearch().isEmpty()) {
            controller.setStorageSearch("");
        } else {
            controller.refreshStoragePage();
        }

        boolean craftablesRequestSent = false;
        if (!controller.getCraftablesSearch().isEmpty()) {
            controller.setCraftablesSearch("");
            craftablesRequestSent = true;
        } else if (controller.isCraftablesShowUnavailable()) {
            controller.setCraftablesShowUnavailable(false);
            craftablesRequestSent = true;
        }
        if (craftablesRequestSent) {
            overlayLastCraftablesStorageRevision = controller.getStorageRevision();
        }
    }

    // =========================================================================
    //  悬浮层拖拽
    // =========================================================================

    public static void beginOverlayDrag(double mouseX, double mouseY, OverlayLayout layout) {
        overlayDragging = true;
        overlayDragOffsetX = mouseX - layout.panelX();
        overlayDragOffsetY = mouseY - layout.panelY();
    }

    public static void updateOverlayDrag(GuiScreen screen, double mouseX, double mouseY, OverlayProfile profile) {
        int sw = overlayVirtualWidth(profile);
        int sh = overlayVirtualHeight(profile);
        int minX = OVERLAY_MARGIN;
        int maxX = Math.max(minX, sw - currentOverlayWidth(profile) - OVERLAY_MARGIN);
        int minY = OVERLAY_MARGIN;
        int maxY = Math.max(minY, sh - overlayHeight(profile) - OVERLAY_MARGIN);
        int panelX = MathHelper.clamp((int) Math.round(mouseX - overlayDragOffsetX), minX, maxX);
        int panelY = MathHelper.clamp((int) Math.round(mouseY - overlayDragOffsetY), minY, maxY);

        ClientRtsController controller = ClientRtsController.get();
        controller.updateStoragePanelLayout(
                normalizeBetween(panelX, minX, maxX),
                normalizeBetween(panelY, minY, maxY),
                controller.getStoragePanelWidthNormalized(),
                controller.getStoragePanelHeightNormalized());
    }

    public static void endOverlayDrag() {
        overlayDragging = false;
    }

    // =========================================================================
    //  状态切换
    // =========================================================================

    public static void disableContainerOverlay() {
        RtsClientUiStateStore.setContainerOverlayEnabled(false);
        overlayInfoOpen = false;
        overlayDragging = false;
        clearOverlaySearchFocus();
        OVERLAY_CRAFT_DIALOG.close();
    }

    public static void toggleOverlayShiftImportEnabled() {
        boolean enabled = !RtsClientUiStateStore.isOverlayShiftImportEnabled();
        RtsClientUiStateStore.setOverlayShiftImportEnabled(enabled);
        if (!enabled) {
            OverlayInteraction.endShiftImportDrag();
        }
    }

    public static boolean isLeftMouseDown() {
        return Mouse.isButtonDown(0);
    }
}
