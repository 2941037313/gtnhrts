package com.rtsforeman.legacy.building.topdown.client.screen.topbar;

import com.rtsforeman.legacy.building.topdown.Config;
import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.building.topdown.client.screen.developer.RtsDeveloperTaskScreen;
import com.rtsforeman.legacy.building.topdown.client.screen.standalone.BuilderScreen;
import com.rtsforeman.legacy.building.topdown.common.build.BuilderMode;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiAction;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiButton;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiButtonId;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiCatalog;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiReducer;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiState;
import com.rtsforeman.legacy.ui.core.topbar.TopBarUiTransition;
import net.minecraft.client.Minecraft;
import cpw.mods.fml.common.Loader;

import java.util.ArrayList;
import java.util.List;

/**
 * 顶栏 Core 状态与 Minecraft 控制器副作用之间的唯一生产边界。
 * 绘制和离屏回放只消费快照；模式切换、持久化和打开窗口仍留在生产端执行。
 */
final class TopBarUiAdapter {
    private TopBarUiAdapter() {
    }

    static TopBarUiState snapshot(BuilderScreen screen, ClientRtsController controller) {
        boolean locked = screen.isBlueprintPlacementModeLocked();
        TopBarUiState.Mode mode = locked ? TopBarUiState.Mode.INTERACT : mode(controller.getMode());
        List<TopBarUiButton> buttons = new ArrayList<>();
        for (TopBarUiButtonId id : TopBarUiCatalog.orderedButtonIds()) {
            boolean visible = visible(id, screen);
            buttons.add(button(id, visible, active(id, mode, screen, controller)));
        }
        return new TopBarUiState(buttons, mode, controller.isStorageLinked(),
                controller.getLinkedStorageName(), controller.isAutoStoreMinedDrops(),
                controller.isFunnelEnabled(),
                screen.isQuickBuildOpen() ? screen.pendingShapeStatusText() : "",
                screen.getPendingGuiBindSlot(), locked);
    }

    static boolean dispatch(TopBarUiAction action, BuilderScreen screen,
                            ClientRtsController controller, int buttonCenterX,
                            int buttonBottomY) {
        TopBarUiTransition transition = TopBarUiReducer.apply(snapshot(screen, controller), action);
        switch (transition.command) {
            case FORCE_INTERACT:
                controller.setMode(BuilderMode.INTERACT);
                controller.setFunnelEnabled(false);
                return true;
            case INTERACT:
                setMode(screen, controller, BuilderMode.INTERACT);
                return true;
            case LINK:
                setMode(screen, controller, BuilderMode.LINK_STORAGE);
                return true;
            case FUNNEL:
                setMode(screen, controller, BuilderMode.FUNNEL);
                return true;
            case ROTATE:
                setMode(screen, controller, BuilderMode.ROTATE);
                return true;
            case QUICK_BUILD:
                screen.toggleQuickBuild();
                screen.persistUiState();
                return true;
            case QUEST_DETECT:
                controller.detectQuestsNow();
                return true;
            case CHUNK_VIEW:
                controller.setChunkCurtainVisible(!controller.isChunkCurtainVisible());
                screen.persistUiState();
                return true;
            case RANGE_CULLING:
                screen.toggleRangeCullingManagement();
                return true;
            case GUIDE:
                screen.toggleTopGuide(buttonCenterX, buttonBottomY);
                return true;
            case DEVELOPER:
                Minecraft.getMinecraft().displayGuiScreen(new RtsDeveloperTaskScreen(screen));
                return true;
            case GEAR:
                screen.toggleGearMenu();
                return true;
            case NONE:
            default:
                return false;
        }
    }

    private static void setMode(BuilderScreen screen, ClientRtsController controller,
                                BuilderMode mode) {
        controller.setMode(mode);
        controller.setFunnelEnabled(false);
        screen.clearShapeBuildSession();
    }

    private static TopBarUiButton button(TopBarUiButtonId id, boolean visible, boolean active) {
        return new TopBarUiButton(id, visible, visible && active);
    }

    private static boolean visible(TopBarUiButtonId id, BuilderScreen screen) {
        switch (id) {
            case INTERACT:
            case ROTATE:
            case QUICK_BUILD:
            case CHUNK_VIEW:
            case GEAR:
                return true;
            case RANGE_CULLING:
                return screen.canUseRangeCulling();
            // 根据统一的纯客户端投影重构方案移除以下旧按钮：
            // 存储绑定 LINK（A2）、漏斗 FUNNEL（A3）、任务检测 QUEST_DETECT（A6）、指南 GUIDE（A9）、开发者 DEVELOPER（A10）
            default:
                return false;
        }
    }

    private static boolean canShowQuickBuildButton(TopBarUiButtonId id, BuilderScreen screen) {
        return id == TopBarUiButtonId.QUICK_BUILD;
    }

    private static boolean active(TopBarUiButtonId id, TopBarUiState.Mode mode,
                                  BuilderScreen screen, ClientRtsController controller) {
        switch (id) {
            case INTERACT: return mode == TopBarUiState.Mode.INTERACT;
            case LINK: return mode == TopBarUiState.Mode.LINK_STORAGE;
            case FUNNEL: return mode == TopBarUiState.Mode.FUNNEL;
            case ROTATE: return mode == TopBarUiState.Mode.ROTATE;
            case QUICK_BUILD: return screen.isQuickBuildOpen();
            case QUEST_DETECT: return controller.isQuestDetectPopupVisible();
            case CHUNK_VIEW: return controller.isChunkCurtainVisible();
            case RANGE_CULLING: return screen.isRangeCullingManagementActive();
            case GUIDE: return screen.isGuideOpen();
            case GEAR: return screen.isGearMenuOpen();
            case DEVELOPER: return false;
            default: return false;
        }
    }

    private static TopBarUiState.Mode mode(BuilderMode mode) {
        switch (mode) {
            case INTERACT: return TopBarUiState.Mode.INTERACT;
            case LINK_STORAGE: return TopBarUiState.Mode.LINK_STORAGE;
            case FUNNEL: return TopBarUiState.Mode.FUNNEL;
            case SELECT_PAN: return TopBarUiState.Mode.CAMERA;
            case ROTATE: return TopBarUiState.Mode.ROTATE;
            default: return TopBarUiState.Mode.IDLE;
        }
    }

    private static boolean isFtbQuestIntegrationLoaded() {
        return Loader.isModLoaded("ftbquests")
                || Loader.isModLoaded("ftb_quests")
                || Loader.isModLoaded("ftblibrary");
    }
}
