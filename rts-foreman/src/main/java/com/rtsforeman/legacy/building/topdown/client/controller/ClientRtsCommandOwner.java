package com.rtsforeman.legacy.building.topdown.client.controller;


import com.rtsforeman.legacy.building.topdown.BuildingModule;
import com.rtsforeman.legacy.building.topdown.client.compat.RtsClientRemoteMenuCompat;
import com.rtsforeman.legacy.building.topdown.client.diagnostic.RtsClientTraceTracker;
import com.rtsforeman.legacy.building.topdown.client.network.RtsClientPacketGateway;
import com.rtsforeman.legacy.building.topdown.client.record.*;
import com.rtsforeman.legacy.building.topdown.client.screen.quickbuild.BuildShape;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.RtsCraftTerminalScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.RtsHomeScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.ultimine.AreaMineShape;
import com.rtsforeman.legacy.building.topdown.client.service.BuildPlacementService;
import com.rtsforeman.legacy.building.topdown.client.service.MiningOperationService;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import com.rtsforeman.legacy.building.topdown.common.persist.RtsClientUiStateStore;
import com.rtsforeman.legacy.building.topdown.common.shape.model.ShapeFillMode;
import com.rtsforeman.legacy.building.topdown.compat.remote.RtsRemoteMenuCompat;
import com.rtsforeman.legacy.building.topdown.network.builder.*;
import com.rtsforeman.legacy.building.topdown.network.camera.S2CRtsCameraAnchorPayload;
import com.rtsforeman.legacy.building.topdown.network.camera.S2CRtsCameraStatePayload;
import com.rtsforeman.legacy.building.topdown.network.craft.S2CRtsCraftFeedbackPayload;
import com.rtsforeman.legacy.building.topdown.network.craft.S2CRtsCraftablesPayload;
import com.rtsforeman.legacy.building.topdown.network.feedback.S2CRtsDamageFeedbackPayload;
import com.rtsforeman.legacy.building.topdown.network.plugin.S2CRtsPluginStatePayload;
import com.rtsforeman.legacy.building.topdown.network.progression.S2CRtsProgressionStatePayload;
import com.rtsforeman.legacy.building.topdown.network.progression.S2CRtsQuestDetectStatusPayload;
import com.rtsforeman.legacy.building.topdown.network.storage.RtsStorageSort;
import com.rtsforeman.legacy.building.topdown.network.storage.S2CRtsRemoteMenuHintPayload;
import com.rtsforeman.legacy.building.topdown.network.storage.S2CRtsStorageDirtyPayload;
import com.rtsforeman.legacy.building.topdown.network.storage.S2CRtsStoragePagePayload;
import com.rtsforeman.legacy.building.topdown.server.workflow.model.RtsWorkflowStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.EntityPlayerSP;
import net.minecraft.client.gui.inventory.GuiCrafting;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.ContainerWorkbench;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import com.rtsforeman.legacy.building.topdown.platform.math.EnumFacing;
import com.rtsforeman.legacy.building.topdown.platform.math.BlockPos;
import com.rtsforeman.legacy.building.topdown.platform.math.MathHelper;
import com.rtsforeman.legacy.building.topdown.platform.math.RayTraceResult;
import com.rtsforeman.legacy.building.topdown.platform.math.Vec3d;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.ChatComponentText;
import com.rtsforeman.legacy.building.topdown.platform.block.BlockState;
import org.lwjgl.input.Keyboard;

import java.util.List;

final class ClientRtsCommandOwner {
    private final ClientRtsController controller;

    ClientRtsCommandOwner(ClientRtsController controller) {
        this.controller = controller;
    }

    void linkStorage(BlockPos pos) {
            controller.storageStateManager.linkStorage(pos);
        }

    void linkStorage(BlockPos pos, boolean allowStore) {
            controller.storageStateManager.linkStorage(pos, allowStore);
        }

    void requestStoragePage(int page) {
            controller.storageStateManager.requestStoragePage(page);
        }

    void updateStoragePageSize(int pageSize) {
            controller.storageStateManager.updateStoragePageSize(pageSize);
        }

    void requestStoragePageIfNoSnapshot(int page) {
            controller.storageStateManager.requestStoragePageIfNoSnapshot(page);
        }

    void refreshStoragePage() {
            controller.storageStateManager.refreshStoragePage();
        }

    void requestCraftables() {
            controller.storageStateManager.requestCraftables();
        }

    void requestMoreCraftables() {
            controller.storageStateManager.requestMoreCraftables();
        }

    void setAutoStoreMinedDrops(boolean enabled) {
            controller.storageStateManager.setAutoStoreMinedDrops(enabled);
        }

    void toggleAutoStoreMinedDrops() {
            controller.storageStateManager.toggleAutoStoreMinedDrops();
        }

    void setStorageSearch(String search) {
            controller.storageStateManager.setStorageSearch(search);
        }

    void setStorageCategory(String category) {
            controller.storageStateManager.setStorageCategory(category);
        }

    void cycleSort() {
            controller.storageStateManager.cycleSort();
        }

    void toggleSortDirection() {
            controller.storageStateManager.toggleSortDirection();
        }

    void prevPage() {
            controller.storageStateManager.prevPage();
        }

    void nextPage() {
            controller.storageStateManager.nextPage();
        }

    void setCraftablesSearch(String search) {
            controller.storageStateManager.setCraftablesSearch(search);
        }

    void setCraftablesShowUnavailable(boolean showUnavailable) {
            controller.storageStateManager.setCraftablesShowUnavailable(showUnavailable);
        }

    void toggleCraftablesShowUnavailable() {
            controller.storageStateManager.toggleCraftablesShowUnavailable();
        }

    void craftRecipeToLinked(String recipeId) {
            controller.storageStateManager.craftRecipeToLinked(recipeId);
        }

    void craftRecipeToLinked(String recipeId, int craftCount) {
            controller.storageStateManager.craftRecipeToLinked(recipeId, craftCount);
        }

    void openCraftTerminal() {
            controller.storageStateManager.setStorageSearch("");
            controller.pendingCraftTerminalOpen = true;
            controller.pendingCraftTerminalOpenTicks = 120;
            controller.beginRemoteMenuOpenGrace();
            RtsClientPacketGateway.sendOpenCraftTerminal();
        }

    void detectQuestsNow() {
            controller.beginQuestDetectScan();
            RtsClientPacketGateway.sendQuestDetectManual();
        }

    void beginQuestDetectScan() {
            long now = System.currentTimeMillis();
            controller.questDetectPhase = S2CRtsQuestDetectStatusPayload.PHASE_STARTED;
            controller.questDetectStartedAtMs = now;
            controller.questDetectFinishedAtMs = 0L;
            controller.questDetectExpiryMs = 0L;
            controller.questDetectScannedTasks = 0;
            controller.questDetectTotalTasks = 0;
            controller.questDetectCompletedTasks = 0;
        }

    void rotateBlock(BlockPos pos) {
            if (pos == null) {
                return;
            }
            RtsClientPacketGateway.sendRotateBlock(pos);
        }

    void rotateBlockStep(
                BlockPos pos,
                EnumFacing axisDirection,
                int quarterTurns) {
            controller.buildPlacementService.rotateBlockStep(
                    pos, axisDirection, quarterTurns);
        }

    void storeHotbarSlotToLinked(int slot) {
            RtsClientPacketGateway.sendStoreHotbarSlot(slot);
        }

    void fillInventoryFromLinked() {
            RtsClientPacketGateway.sendFillInventory();
        }

    void unlinkLinkedStorage(BlockPos pos) {
            RtsClientPacketGateway.sendUnlinkStorage(pos);
        }

    void updateLinkedStorageSettings(BlockPos pos, boolean extractOnly, int priority) {
            RtsClientPacketGateway.sendUpdateLinkedStorage(pos, extractOnly, priority);
        }

    boolean shouldUseRtsCraftTerminalScreen(GuiCrafting craftingScreen) {
            return controller.pendingCraftTerminalOpen;
        }

    void quickDropSelectedItem(String itemId, int amount, Vec3d dropPos) {
            if (itemId == null || itemId.trim().isEmpty() || dropPos == null) {
                return;
            }
            RtsClientPacketGateway.sendQuickDrop(itemId, amount, dropPos);
        }

    void applyStoragePage(S2CRtsStoragePagePayload payload) {
            controller.storageStateManager.applyStoragePage(payload, controller::refreshSelectedItemPreviewFromStorage);
        }

    void applyCraftables(S2CRtsCraftablesPayload payload) {
            controller.storageStateManager.applyCraftables(payload);
        }

    void applyCraftFeedback(S2CRtsCraftFeedbackPayload payload) {
            controller.storageStateManager.applyCraftFeedback(payload);
        }

    void applyStorageDirty(S2CRtsStorageDirtyPayload payload) {
            controller.storageStateManager.applyStorageDirty(payload);
        }

    void refreshSelectedItemPreviewFromStorage() {
            controller.buildPlacementService.syncSelectedPreviewFromStorage(
                    controller.storageStateManager.getInternalStorageEntries(),
                    controller.storageStateManager.hasStoragePageSnapshot(),
                    controller.storageStateManager.getStorageTotalCount(controller.buildPlacementService.getSelectedItemId()));
        }

    void applyRemoteMenuHint(S2CRtsRemoteMenuHintPayload payload) {
            Minecraft minecraft = Minecraft.getMinecraft();
            BlockPos target = payload == null ? null : payload.pos();
            long traceId = payload == null ? 0L : payload.traceId();
            long distance = target != null && minecraft.thePlayer != null
                    ? Math.round(Math.sqrt(com.rtsforeman.legacy.building.topdown.platform.player.PlayerCompat.distanceSqToCenter(minecraft.thePlayer, target)))
                    : -1L;
            if (traceId != 0L) {
                RtsClientTraceTracker.hintReceived(
                        traceId, target, distance, ClientRtsController.REMOTE_MENU_OPEN_GRACE_TICKS);
                controller.beginRemoteMenuOpenGrace();
            } else {
                // 旧式提示仍可预放宽客户端校验，但不制造无法归因的 HINT_TIMEOUT。
                RtsRemoteMenuCompat.beginClientRemoteMenuOpen();
            }
        }

    void applyRemoteMenuResult(S2CRtsRemoteMenuResultPayload payload) {
            if (payload == null) return;
            RtsClientTraceTracker.resultReceived(payload);
            if (payload.outcome() == S2CRtsRemoteMenuResultPayload.MENU_OPENED) {
                controller.beginRemoteMenuOpenGrace();
                return;
            }
            controller.pendingRemoteMenuOpenTicks = 0;
            controller.screenlessRemoteMenuTicks = 0;
            controller.clearRemoteMenuValidationState();
        }

    void applyDamageFeedback(S2CRtsDamageFeedbackPayload payload) {
            Minecraft minecraft = Minecraft.getMinecraft();
            if (minecraft.thePlayer == null) {
                return;
            }
            if (minecraft.currentScreen instanceof BuilderScreen) {
                BuilderScreen builderScreen = (BuilderScreen) minecraft.currentScreen;
                builderScreen.triggerDamageFlash();
            }
            if (RtsClientUiStateStore.isRtsSoundsEnabled() && controller.isDamageSoundEnabled()) {
                float volume = MathHelper.clamp(0.45F + Math.max(0.0F, payload.amount()) * 0.08F, 0.45F, 1.2F);
                minecraft.thePlayer.playSound("game.player.hurt", volume, 1.0F);
            }
            if (payload.lowHealth() && controller.isDamageAutoReturnEnabled() && controller.enabled) {
                RtsClientPacketGateway.sendToggleCamera(controller.isStartCameraAtPlayerHead());
            }
        }

    void applyQuestDetectStatus(S2CRtsQuestDetectStatusPayload payload) {
            if (payload == null) {
                return;
            }
            long now = System.currentTimeMillis();
            if (payload.phase() == S2CRtsQuestDetectStatusPayload.PHASE_STARTED) {
                if (controller.questDetectPhase != S2CRtsQuestDetectStatusPayload.PHASE_STARTED) {
                    controller.beginQuestDetectScan();
                }
                controller.questDetectScannedTasks = Math.max(0, payload.scannedTasks());
                controller.questDetectTotalTasks = Math.max(0, payload.totalTasks());
                controller.questDetectCompletedTasks = Math.max(0, payload.completedTasks());
                return;
            }
            if (controller.questDetectStartedAtMs <= 0L) {
                controller.questDetectStartedAtMs = now;
            }
            controller.questDetectPhase = payload.phase();
            controller.questDetectFinishedAtMs = now;
            controller.questDetectExpiryMs = now + ClientRtsController.QUEST_DETECT_RESULT_VISIBLE_MS;
            controller.questDetectScannedTasks = Math.max(0, payload.scannedTasks());
            controller.questDetectTotalTasks = Math.max(0, payload.totalTasks());
            controller.questDetectCompletedTasks = Math.max(0, payload.completedTasks());
        }

    void applyMineProgress(S2CRtsMineProgressPayload payload) {
            controller.miningOperationService.applyMineProgress(payload.pos(), payload.stage());
        }

    void applyProgressionState(S2CRtsProgressionStatePayload payload) {
            controller.progressionStateManager.applyProgressionState(payload, () -> controller.homeSelectionMode = false);
        }

    void applyPluginState(S2CRtsPluginStatePayload payload) {
            controller.pluginStateManager.applyPluginState(payload);
        }

    void requestPluginState() {
            RtsClientPacketGateway.sendRequestPlugins();
        }

    void installPluginFromInventorySlot(int inventorySlot) {
            RtsClientPacketGateway.sendInstallPluginFromInventorySlot(inventorySlot);
        }

    void uninstallPlugin(String pluginId) {
            RtsClientPacketGateway.sendUninstallPlugin(pluginId);
        }

    void requestProgressionState() {
            controller.progressionStateManager.requestProgressionState();
        }

    void setSurvivalProgressionEnabled(boolean enabled) {
            controller.progressionStateManager.setSurvivalProgressionEnabled(enabled, () -> controller.homeSelectionMode = false);
        }

    void setHome(BlockPos pos) {
            controller.progressionStateManager.setHome(pos);
        }

    void beginHomeSelection() {
            controller.progressionStateManager.beginHomeSelection();
        }

    void beginRemoteMenuOpenGrace() {
            controller.pendingRemoteMenuOpenTicks = Math.max(
                    controller.pendingRemoteMenuOpenTicks,
                    ClientRtsController.REMOTE_MENU_OPEN_GRACE_TICKS);
            controller.screenlessRemoteMenuTicks = 0;
            RtsRemoteMenuCompat.beginClientRemoteMenuOpen();
        }

    void handleRemoteMenuOpenFailure(Minecraft minecraft, Throwable throwable) {
            String menuClass = minecraft.thePlayer != null && minecraft.thePlayer.openContainer != null
                    ? minecraft.thePlayer.openContainer.getClass().getName()
                    : "null";
            String screenClass = minecraft.currentScreen != null ? minecraft.currentScreen.getClass().getName() : "null";
            RtsClientTraceTracker.openFailed(menuClass, screenClass, throwable);
            controller.clearRemoteMenuValidationState();
            controller.pendingRemoteMenuOpenTicks = 0;
            if (minecraft.thePlayer != null) {
                RtsClientPacketGateway.sendCloseRemoteMenu();
                minecraft.thePlayer.closeScreen();
                com.rtsforeman.legacy.building.projection.ProjectionManager.postHudToast("Open failed.");
            }
            minecraft.displayGuiScreen(null);
        }

    void clearRemoteMenuValidationState() {
            controller.relaxedRemoteMenu = null;
            RtsRemoteMenuCompat.clearClientRemoteMenu();
        }

    boolean isLocalPlayerCreative() {
            Minecraft minecraft = Minecraft.getMinecraft();
            return minecraft != null && minecraft.thePlayer != null
                    && minecraft.thePlayer.capabilities.isCreativeMode;
        }

}
