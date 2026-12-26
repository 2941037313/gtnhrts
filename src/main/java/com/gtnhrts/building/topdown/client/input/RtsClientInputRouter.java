package com.gtnhrts.building.topdown.client.input;

import com.gtnhrts.building.topdown.client.input.overlay.ContainerTools;
import com.gtnhrts.ui.screen.ImeFocusBridge;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.building.topdown.client.screen.standalone.RtsCraftTerminalScreen;
import com.gtnhrts.building.topdown.common.persist.RtsClientUiStateStore;
import com.gtnhrts.building.topdown.network.RtsPayloadRegistrar;
import com.gtnhrts.building.topdown.network.storage.C2SRtsReturnCarriedPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.inventory.GuiContainer;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import com.gtnhrts.building.topdown.platform.registry.RtsRegistries;
import org.lwjgl.input.Keyboard;

import static com.gtnhrts.building.topdown.client.input.RtsClientInputGate.*;
import static com.gtnhrts.building.topdown.client.input.overlay.OverlayInputHandler.*;
import static com.gtnhrts.building.topdown.client.input.overlay.OverlayInteraction.*;

/**
 * 容器叠层的键盘、字符输入与关闭清理唯一 owner。
 *
 * <p>本类消费已经通过事件门面的输入并维护搜索/关闭语义；它不处理鼠标几何、
 * 不绘制界面，也不注册事件。真实网络与容器副作用仍由原适配器执行。</p>
 */
final class RtsClientInputRouter {
    private RtsClientInputRouter() {
    }

    static boolean onScreenKeyPressed(GuiScreen screen, int keyCode, char typedChar) {
        if (!RtsClientInputPolicy.canHandleOverlayInput(screen)) {
            return false;
        }

        if (OVERLAY_CRAFT_DIALOG.isOpen()) {
            OVERLAY_CRAFT_DIALOG.keyPressed(keyCode, 0, 0);
            submitOverlayCraftDialogIfReady();
            return true;
        }

        if (!ContainerTools.expanded(screen) || !overlaySearchFocused && !overlayCraftSearchFocused) {
            return false;
        }

        boolean ctrl = GuiScreen.isCtrlKeyDown();
        boolean craftSearch = overlayCraftSearchFocused;

        if (keyCode == Keyboard.KEY_ESCAPE) {
            if (craftSearch) {
                overlayCraftSearchDraft = "";
                overlayCraftSearchFocused = false;
                syncOverlayImeFocus();
                applyOverlayCraftSearch();
            } else {
                overlaySearchDraft = "";
                overlaySearchFocused = false;
                syncOverlayImeFocus();
                ClientRtsController.get().setStorageSearch("");
            }
            return true;
        }
        if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
            if (craftSearch) {
                overlayCraftSearchFocused = false;
                syncOverlayImeFocus();
                applyOverlayCraftSearch();
            } else {
                overlaySearchFocused = false;
                syncOverlayImeFocus();
            }
            return true;
        }
        if (keyCode == Keyboard.KEY_BACK) {
            if (craftSearch) {
                if (!overlayCraftSearchDraft.isEmpty()) {
                    overlayCraftSearchDraft = overlayCraftSearchDraft.substring(0, overlayCraftSearchDraft.length() - 1);
                }
            } else if (!overlaySearchDraft.isEmpty()) {
                overlaySearchDraft = overlaySearchDraft.substring(0, overlaySearchDraft.length() - 1);
                ClientRtsController.get().setStorageSearch(overlaySearchDraft);
            }
            return true;
        }
        if (keyCode == Keyboard.KEY_DELETE) {
            if (craftSearch) {
                overlayCraftSearchDraft = "";
            } else {
                overlaySearchDraft = "";
                ClientRtsController.get().setStorageSearch("");
            }
            return true;
        }
        if (ctrl && keyCode == Keyboard.KEY_V) {
            String clip = GuiScreen.getClipboardString();
            if (clip != null && !clip.isEmpty()) {
                appendSearchText(clip, craftSearch);
            }
            return true;
        }

        int physicalKeyCode = ImeFocusBridge.normalizePhysicalKeyCode(keyCode);
        boolean sdlImeActive = ImeFocusBridge.isLwjgl3ifyTextInputActive();
        if (ImeFocusBridge.shouldSkipDuplicatePhysicalChar(typedChar, physicalKeyCode, ctrl, sdlImeActive)) {
            return true;
        }
        if (!Character.isISOControl(typedChar)) {
            appendSearchText(Character.toString(typedChar), craftSearch);
            if (sdlImeActive) {
                ImeFocusBridge.clearLwjgl3ifyTextBuffer();
            }
        }
        return true;
    }

    static void onScreenClosing(GuiScreen screen) {
        captureLeftRelease = false;
        captureRightRelease = false;
        overlaySearchFocused = false;
        overlaySearchDraft = "";
        overlayCraftSearchFocused = false;
        overlayCraftSearchDraft = "";
        releaseOverlayImeFocus();
        overlayInfoOpen = false;
        overlayCraftScroll = 0;
        overlayLastCraftablesStorageRevision = -1;
        activeOverlayScreen = null;
        ContainerTools.close();
        endShiftImportDrag();
        OVERLAY_CRAFT_DIALOG.close();
        clearPendingCraftRefill();
        if (!ClientRtsController.get().canUseStorageOverlay()) {
            pendingOverlayCarriedItemId = "";
            return;
        }
        if (screen instanceof BuilderScreen) {
            return;
        }
        if (screen instanceof RtsCraftTerminalScreen) {
            pendingOverlayCarriedItemId = "";
            return;
        }
        if (!(screen instanceof GuiContainer)) {
            pendingOverlayCarriedItemId = "";
            return;
        }

        if (pendingOverlayCarriedItemId == null || pendingOverlayCarriedItemId.trim().isEmpty()) {
            return;
        }

        Minecraft minecraft = Minecraft.getMinecraft();
        if (minecraft.thePlayer == null) {
            pendingOverlayCarriedItemId = "";
            return;
        }

        ItemStack carried = minecraft.thePlayer.inventory.getItemStack();
        if (com.gtnhrts.building.topdown.platform.storage.StackCompat.isEmpty(carried)) {
            pendingOverlayCarriedItemId = "";
            return;
        }

        ResourceLocation carriedId = RtsRegistries.ITEMS.getKey(carried.getItem());
        if (carriedId == null || !pendingOverlayCarriedItemId.equals(carriedId.toString())) {
            pendingOverlayCarriedItemId = "";
            return;
        }

        RtsPayloadRegistrar.sendToServer(new C2SRtsReturnCarriedPayload(
                pendingOverlayCarriedItemId, carried.stackSize));
        minecraft.thePlayer.inventory.setItemStack(null);
        pendingOverlayCarriedItemId = "";
    }

}
