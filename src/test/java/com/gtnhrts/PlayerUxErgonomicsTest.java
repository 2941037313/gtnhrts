package com.gtnhrts;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.compat.nei.RtsRecipeButtonHandler;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.IRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.ui.hud.RtsHudOverlay;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidOverlays;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证全部玩家交互体验（UX）与人体工学改进的纯 Java 无头回归测试套件
 * （零 Minecraft 或 LWJGL 运行时类加载）。
 */
public class PlayerUxErgonomicsTest {

    @Test
    void pauseResumeSnapshotEmergencyStopAndChainFetchPolicies() throws Exception {
        // 1. ActiveJobSnapshot 完整暴露 userPaused、furnaceSuspended 与 furnaceReadyForResume 状态位
        CraftingUiApi.ActiveJobSnapshot idle = CraftingUiApi.ActiveJobSnapshot.idle();
        assertFalse(idle.active);
        assertFalse(idle.isPausedOrSuspended());

        CraftingUiApi.ActiveJobSnapshot pausedSnap = new CraftingUiApi.ActiveJobSnapshot(
                true, ProductionJob.State.RUNNING, "高炉控制器", 1, "Dispatching",
                2, 5, 1, false, true, false, false, "", null);
        assertTrue(pausedSnap.userPaused);
        assertFalse(pausedSnap.furnaceSuspended);
        assertTrue(pausedSnap.isPausedOrSuspended());

        CraftingUiApi.ActiveJobSnapshot furnaceReadySnap = new CraftingUiApi.ActiveJobSnapshot(
                true, ProductionJob.State.RUNNING, "钢锭", 32, "Smelting",
                1, 2, 1, false, false, true, true, "", null);
        assertTrue(furnaceReadySnap.furnaceSuspended);
        assertTrue(furnaceReadySnap.furnaceReadyForResume);
        assertTrue(furnaceReadySnap.isPausedOrSuspended());

        // 2. 紧急停止（notify=true）同步暂停自动建造/自动拆除；内部静默调用的 stopAll(false) 则不打断建造队列
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoBuildOnStop(true, true, true, 5));
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoBuildOnStop(true, false, true, 3),
                "Emergency stop between two projections must also pause auto-build");
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoBuildOnStop(true, false, true, 0),
                "Empty projection queue should not flip auto-build toggle unnecessarily");
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoBuildOnStop(false, true, true, 5),
                "Internal stopAll(false) must NOT disable auto-build");

        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoDemolishOnStop(true, true, true, 4));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoDemolishOnStop(false, true, true, 4));

        // 3. 容器界面被意外关闭时触发单次自动重规划/自愈恢复
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Failed: Crafting station GUI closed during grid fill", 0));
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Storage GUI closed unexpectedly", 0));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Storage GUI closed unexpectedly", 1),
                "Second GUI-closed failure must stop instead of looping infinitely");
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Missing base material", 0));

        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Timed out opening GUI of 工作台 @(-96, 4, 983)", 0));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Timed out opening GUI of 工作台 @(-96, 4, 983)", 1));

        // 4. 投影取料顺路开箱范围由“最多 6 站 / 10m”放宽至“最多 8 站 / 14m（距离平方 196.0）”
        assertEquals(8, TaskManager.ProjectionFetchPlanner.MAX_CHAINED_STOPS);
        assertEquals(196.0, TaskManager.ProjectionFetchPlanner.MAX_CHAINED_DIST_SQ, 0.001);
        assertTrue(TaskManager.ProjectionFetchPlanner.canChainNearbyStorageStop(7, 196.0, false),
                "Stop #8 (index 7) at 14m must be allowed");
        assertFalse(TaskManager.ProjectionFetchPlanner.canChainNearbyStorageStop(8, 25.0, false),
                "Beyond 8 chained stops must stop chaining");
        assertFalse(TaskManager.ProjectionFetchPlanner.canChainNearbyStorageStop(2, 197.0, false),
                "Chest beyond 14m must not chain");
        assertTrue(TaskManager.ProjectionFetchPlanner.canChainNearbyStorageStop(7, 9999.0, true),
                "Virtual carried backpack / AE2 wireless ignores distance up to 8 stops");

        // 5. 源码级静态守卫：确保非破坏性 UI 暂停/恢复及 TaskManager 修复未被回退
        String tmSrc = readUtf8("src/main/java/com/gtnhrts/production/execution/TaskManager.java");
        int captureIdx = tmSrc.indexOf("boolean wasRunningQueue = this.runningQueue;");
        int resetIdx = tmSrc.indexOf("this.runningQueue = false;", captureIdx);
        assertTrue(captureIdx > 0 && resetIdx > captureIdx,
                "TaskManager.stopAll must capture wasRunningQueue BEFORE resetting this.runningQueue = false");
        assertTrue(tmSrc.contains("activeDirectFetch.getFailureReason()"),
                "activeDirectFetch failure notice must report getFailureReason(), not getStatusText()");

        String cmdSrc = readUtf8("src/main/java/com/gtnhrts/ui/screen/LiquidCommanderScreen.java");
        assertFalse(cmdSrc.contains("RtsUiApi.get().stopAll(false)"),
                "LiquidCommanderScreen must use togglePauseOrStopFromHotkey() for pause/resume and stopAll(true) for emergency stop");

        String islSrc = readUtf8("src/main/java/com/gtnhrts/ui/island/RtsDynamicIsland.java");
        assertFalse(islSrc.contains("RtsUiApi.get().stopAll(false)"),
                "RtsDynamicIsland must use togglePauseOrStopFromHotkey() for pause/resume and stopAll(true) for emergency stop");
    }

    @Test
    void botContainerKeyGuardWatchLockFocusRestoreWasdHintAndMixinLeakGuards() {
        // 1. 机器人接管容器期间的按键分类：Esc 与 P 安全暂停，Shift+P 强制急停，E 键被拦截防误关窗
        int stopCode = 25; // KEY_P
        int invCode = 18;  // KEY_E
        assertEquals(AutoInputGuard.ScreenLockPolicy.BotContainerKeyAction.PAUSE_OR_TOGGLE,
                AutoInputGuard.ScreenLockPolicy.classifyBotContainerKey(1, stopCode, invCode, false),
                "Esc on bot-owned container must cleanly pause instead of closing container mid-click");
        assertEquals(AutoInputGuard.ScreenLockPolicy.BotContainerKeyAction.PAUSE_OR_TOGGLE,
                AutoInputGuard.ScreenLockPolicy.classifyBotContainerKey(stopCode, stopCode, invCode, false));
        assertEquals(AutoInputGuard.ScreenLockPolicy.BotContainerKeyAction.HARD_STOP,
                AutoInputGuard.ScreenLockPolicy.classifyBotContainerKey(stopCode, stopCode, invCode, true));
        assertEquals(AutoInputGuard.ScreenLockPolicy.BotContainerKeyAction.BLOCK_CONTAINER_CLOSE,
                AutoInputGuard.ScreenLockPolicy.classifyBotContainerKey(invCode, stopCode, invCode, false),
                "Inventory key [E] on bot-owned container must be blocked from closing the container");

        assertEquals(AutoInputGuard.ScreenLockPolicy.BotContainerKeyAction.PASS_THROUGH,
                AutoInputGuard.ScreenLockPolicy.classifyBotContainerKey(19, stopCode, invCode, false));
        assertEquals(AutoInputGuard.ScreenLockPolicy.BotContainerKeyAction.PASS_THROUGH,
                AutoInputGuard.ScreenLockPolicy.classifyBotContainerKey(0, stopCode, invCode, false));

        // 2. WatchLockPauseTracker 精确保存并还原玩家原有的 pauseOnLostFocus 设置（兼容 true 与 false）
        AutoInputGuard.ScreenLockPolicy.WatchLockPauseTracker tracker =
                new AutoInputGuard.ScreenLockPolicy.WatchLockPauseTracker();
        assertNull(tracker.getSaved());
        assertFalse(tracker.onToggle(true, true), "Enabling watchLocked sets pauseOnLostFocus=false");
        assertEquals(Boolean.TRUE, tracker.getSaved());
        assertFalse(tracker.onToggle(true, false), "Repeated tick sync must NOT overwrite saved true with false");
        assertEquals(Boolean.TRUE, tracker.getSaved());
        assertTrue(tracker.onToggle(false, false), "Disabling watchLocked must restore original true");
        assertNull(tracker.getSaved());

        assertFalse(tracker.onToggle(true, false));
        assertEquals(Boolean.FALSE, tracker.getSaved());
        assertFalse(tracker.onToggle(false, false), "Original false setting is also preserved");

        // 3. 自动寻路行走期间玩家按下 WASD 时的节流提示逻辑
        assertTrue(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(true, false, true, 10_000L, 0L));
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(true, false, true, 12_000L, 10_000L),
                "Hint must throttle within 5s cooldown");
        assertTrue(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(true, false, true, 15_000L, 10_000L),
                "Hint may fire again after 5s cooldown");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(true, true, true, 20_000L, 0L),
                "Never show WASD walk hint when a GUI screen is open");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(false, false, true, 20_000L, 0L));

        // 4. MixinMinecraft 的 allowUserInput 守卫：绝不在聊天栏、暂停菜单、玩家背包、NEI 配方页或 RTS 界面上强行覆写为 true
        String[] blockedScreens = {
                "net.minecraft.client.gui.GuiChat",
                "net.minecraft.client.gui.GuiIngameMenu",
                "net.minecraft.client.gui.inventory.GuiInventory",
                "net.minecraft.client.gui.inventory.GuiContainerCreative",
                "codechicken.nei.recipe.GuiCraftingRecipe",
                "codechicken.nei.recipe.GuiUsageRecipe",
                "com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen",
                "com.gtnhrts.ui.screen.LiquidCommanderScreen"
        };
        for (String cls : blockedScreens) {
            assertFalse(AutoInputGuard.ScreenLockPolicy.shouldAllowUserInputWhilePathing(true, false, cls, false),
                    "Must NOT force allowUserInput=true on " + cls);
            assertFalse(AutoInputGuard.ScreenLockPolicy.shouldAllowUserInputWhilePathing(true, false, cls, true),
                    "Must NOT force allowUserInput=true on interactive " + cls);
        }
        assertTrue(AutoInputGuard.ScreenLockPolicy.shouldAllowUserInputWhilePathing(false, true, "custom.HudScreen", true),
                "Screens with native allowUserInput=true retain their native flag");

        // 5. 交互式 GUI 打开期间 MixinKeyBinding / MixinGameSettings 对模拟潜行键的隔离守卫
        assertTrue(AutoInputGuard.ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(true, true, true, true),
                "Synthetic Navigation Sneak MUST be suppressed when an interactive GUI (NEI/Inventory) is open");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(true, false, true, true),
                "Flight/Jump/Forward keys remain active while pathing");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(true, true, false, false),
                "In-world Sneak remains active when no screen is open");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(true, true, true, false),
                "Bot-driven non-interactive container keeps Navigation state intact");
    }

    @Test
    void neiRightClickUsageRecipeButtonBoundsAndQuantityPickerEnterAndWheel() throws Exception {
        // GuiUsageRecipe 用 item 查询物品的用途。
        assertEquals("item", NeiBridge.SidebarClickPolicy.rightClickRecipeMode());
        assertEquals(NeiBridge.SidebarClickPolicy.Action.OPEN_USAGE,
                NeiBridge.SidebarClickPolicy.resolveClickAction(1, false, true, false, true));
        assertEquals(NeiBridge.SidebarClickPolicy.Action.OPEN_USAGE,
                NeiBridge.SidebarClickPolicy.resolveClickAction(1, true, false, false, true));
        assertEquals(NeiBridge.SidebarClickPolicy.Action.OPEN_QUANTITY_PICKER,
                NeiBridge.SidebarClickPolicy.resolveClickAction(0, false, true, false, true));
        assertEquals(NeiBridge.SidebarClickPolicy.Action.SELECT_PROJECTION,
                NeiBridge.SidebarClickPolicy.resolveClickAction(0, true, false, false, true));
        assertEquals(NeiBridge.SidebarClickPolicy.Action.OPEN_QUANTITY_PICKER,
                NeiBridge.SidebarClickPolicy.resolveClickAction(0, true, false, true, true));

        String neiSrc = readUtf8("src/main/java/com/gtnhrts/compat/nei/NeiBridge.java");
        assertTrue(neiSrc.contains("GuiUsageRecipe.openRecipeGui("),
                "NeiBridge.onMouseUp right-click must call GuiUsageRecipe.openRecipeGui");

        // 2. RtsRecipeButton 点击边界、快捷键数量和悬浮提示
        assertTrue(RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(100, 50, 100, 50, 12, 12));
        assertTrue(RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(111, 61, 100, 50, 12, 12));
        assertFalse(RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(99, 50, 100, 50, 12, 12));
        assertFalse(RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(112, 50, 100, 50, 12, 12),
                "Releasing mouse outside [R] button must NOT trigger crafting");
        assertFalse(RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(105, 62, 100, 50, 12, 12));

        assertEquals(0, RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(false, false, 64));
        assertEquals(1, RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(true, false, 64),
                "Shift hotkey crafts one item");
        assertEquals(64, RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(false, true, 64),
                "Ctrl-click previews one stack (64)");
        assertEquals(16, RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(false, true, 16),
                "Ctrl-click on a 16-stack item previews 16");
        assertEquals(1, RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(false, true, 1),
                "A stack of a non-stackable tool is one tool");
        assertEquals(16000, RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(false, true, 1, true));
        assertEquals(1000, RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(true, false, 1, true));
        assertEquals(1, RtsRecipeButtonHandler.ButtonPolicy.dragCount(true, false, 1, false));
        assertEquals(1, RtsRecipeButtonHandler.ButtonPolicy.dragCount(false, true, 1, false));
        assertEquals(16, RtsRecipeButtonHandler.ButtonPolicy.dragCount(false, true, 16, false));
        assertEquals(16, RtsRecipeButtonHandler.ButtonPolicy.dragCount(true, false, 64, false));
        assertEquals(64000, RtsRecipeButtonHandler.ButtonPolicy.dragCount(false, true, 1, true));
        assertEquals("左键加入任务列表 · 右键立即下单",
                RtsRecipeButtonHandler.ButtonPolicy.TOOLTIP_HINT_ZH);

        String zhLang = readUtf8("src/main/resources/assets/gtnhrts/lang/zh_CN.lang");
        assertTrue(zhLang.contains("gui.gtnhrts.nei_btn.add_desc=" + com.gtnhrts.compat.nei.RtsRecipeButtonHandler.ButtonPolicy.TOOLTIP_HINT_ZH));
        assertTrue(readUtf8("src/main/resources/assets/gtnhrts/lang/en_US.lang")
                .contains("gui.gtnhrts.nei_btn.add_desc=" + RtsRecipeButtonHandler.ButtonPolicy.TOOLTIP_HINT_EN));

        assertTrue(zhLang.lines().anyMatch("gui.gtnhrts.nei_btn.preview_desc=左键合成预览 · 右键合成树"::equals));
        assertTrue(zhLang.lines().anyMatch("gui.gtnhrts.nei_btn.add_desc=左键加入任务列表 · 右键立即下单"::equals));
        assertEquals("Left-click for preview · Right-click for crafting tree", RtsRecipeButtonHandler.ButtonPolicy.PREVIEW_HINT_EN);
        // 3. 数量选择器：普通回车 -> OPEN_RECIPE_TREE（查看合成树），Shift+回车 -> START_IMMEDIATELY（立即合成），Ctrl+回车 -> QUEUE_ONLY（加入队列），以及滚轮调节（±1 / ±10 / ±64）
        assertEquals(LiquidOverlays.QuantityMath.ConfirmAction.OPEN_RECIPE_TREE,
                LiquidOverlays.QuantityMath.resolveEnterAction(false, false),
                "Plain Enter/NumpadEnter must enter the Recipe Tree first so player can review/pick recipes");
        assertEquals(LiquidOverlays.QuantityMath.ConfirmAction.START_IMMEDIATELY,
                LiquidOverlays.QuantityMath.resolveEnterAction(true, false),
                "Shift+Enter must start/enqueue immediately");
        assertEquals(LiquidOverlays.QuantityMath.ConfirmAction.QUEUE_ONLY,
                LiquidOverlays.QuantityMath.resolveEnterAction(false, true),
                "Ctrl+Enter must queue-only without leaving current screen");
        assertFalse(LiquidOverlays.QuantityMath.shouldStartImmediatelyOnEnter(false),
                "Plain Enter must NOT skip the Recipe Tree");
        assertTrue(LiquidOverlays.QuantityMath.shouldStartImmediatelyOnEnter(true),
                "Shift+Enter must trigger immediate start/enqueue");

        assertEquals(1, LiquidOverlays.QuantityMath.wheelStepDelta(120, false, false));
        assertEquals(-1, LiquidOverlays.QuantityMath.wheelStepDelta(-120, false, false));
        assertEquals(10, LiquidOverlays.QuantityMath.wheelStepDelta(120, true, false));
        assertEquals(-10, LiquidOverlays.QuantityMath.wheelStepDelta(-120, true, false));
        assertEquals(64, LiquidOverlays.QuantityMath.wheelStepDelta(120, false, true));
        assertEquals(-64, LiquidOverlays.QuantityMath.wheelStepDelta(-120, false, true));

        LiquidWidgets ui = new LiquidWidgets();
        LiquidOverlays overlays = new LiquidOverlays();
        ItemKey sampleKey = ItemKey.of("gregtech:gt.blockmachines", 100, "低压组装机");
        overlays.openQuantityPickerHeadless(ui, sampleKey, null);
        assertTrue(overlays.isQuantityPickerOpen());
        assertEquals("1", overlays.getQuantityInputValue());

        overlays.scroll(120, false, false);  // +1 -> 2
        assertEquals("2", overlays.getQuantityInputValue());
        overlays.scroll(120, true, false);   // Shift+滚轮上滚 +10 -> 12
        assertEquals("12", overlays.getQuantityInputValue());
        overlays.scroll(120, false, true);   // Ctrl+滚轮上滚 +64 -> 76
        assertEquals("76", overlays.getQuantityInputValue());
        overlays.scroll(-120, true, false);  // Shift+滚轮下滚 -10 -> 66
        assertEquals("66", overlays.getQuantityInputValue());
        overlays.scroll(-120, false, true);  // Ctrl+滚轮下滚 -64 -> 2
        assertEquals("2", overlays.getQuantityInputValue());
        overlays.scroll(-240, false, false); // 再减 2 -> 下限截断在 1
        assertEquals("1", overlays.getQuantityInputValue());
        overlays.close(ui);

        // 4. Enter opens the detached tree with the requested amount and machine.
        var opened = new java.util.concurrent.atomic.AtomicReference<ProductionQueue.QueueEntry>();
        overlays = new LiquidOverlays(opened::set);
        ProductionQueue.get().clear();
        ProductionQueue.get().clearPinnedRecipes();
        ItemKey rodKey = ItemKey.of("gregtech:gt.metaitem.01", 23305, "钢杆");
        overlays.openQuantityPickerHeadless(ui, rodKey, "gt.recipe.extruder");
        overlays.handleKeyTyped(ui, '1', 2, false, false, null);
        overlays.handleKeyTyped(ui, '6', 7, false, false, null);
        assertEquals("16", overlays.getQuantityInputValue());
        String[] toastCapture = { "" };
        overlays.handleKeyTyped(ui, '\r', 28, false, false, s -> toastCapture[0] = s);
        assertFalse(overlays.isQuantityPickerOpen(), "Quantity Picker must close on Enter");
        assertEquals(0, ProductionQueue.get().size());
        assertNull(ProductionQueue.get().getSelectedEntry());
        ProductionQueue.QueueEntry manual = opened.get();
        assertNotNull(manual);
        assertEquals(16, manual.getCount());
        assertTrue(manual.hasRoutePin(rodKey));
        assertEquals("gt.recipe.extruder", ProductionQueue.get().getEffectivePinnedRecipes(manual).get(rodKey.canonicalKey()));
        assertFalse(ProductionQueue.get().manualPins().containsKey(rodKey.canonicalKey()));
        assertTrue(toastCapture[0].contains("合成树") || toastCapture[0].contains("Recipe Tree"),
                "Plain Enter toast must indicate opening Recipe Tree, got: " + toastCapture[0]);
        ProductionQueue.get().clear();
        ProductionQueue.get().clearPinnedRecipes();
    }

    @Test
    void islandTonePreservationTaskSlotPinningBuilder3DAndSmoothScrollChecks() {
        // 1. 灵动岛提示色调保护：RtsHudOverlay 绝不用普通 "info" 覆盖尚未过期的 "err"/"ok"/"warn" 状态
        assertEquals("err", TaskManager.StopAndRecoveryPolicy.classifyChatTone("\u00a7c[GTNH-RTS] Failed"));
        assertEquals("ok", TaskManager.StopAndRecoveryPolicy.classifyChatTone("\u00a7a[GTNH-RTS] Completed"));
        assertEquals("warn", TaskManager.StopAndRecoveryPolicy.classifyChatTone("\u00a7e[GTNH-RTS] Paused"));

        assertFalse(RtsHudOverlay.LayoutPolicy.shouldPublishGlobalToastToIsland(
                "执行失败: 缺少铜板", true, true, 10L),
                "Toast already published to island by sendChat must NOT be re-published as info");
        assertFalse(RtsHudOverlay.LayoutPolicy.shouldPublishGlobalToastToIsland(
                "烧制完成", false, true, 120L),
                "Fresh non-info notice on island must NOT be clobbered within 600ms window");
        assertTrue(RtsHudOverlay.LayoutPolicy.shouldPublishGlobalToastToIsland(
                "已撤回 4 个投影", false, false, 2000L),
                "Standalone HUD toast still forwards to Dynamic Island when no notice conflicts");
        assertEquals("err", RtsHudOverlay.LayoutPolicy.resolveToastTone("info", "投影建造失败: 周围无支撑"));
        assertEquals("ok", RtsHudOverlay.LayoutPolicy.resolveToastTone("ok", "任意消息"));

        // 2. MuoniumIslandBridge.resolveSlotOrder 在任务运行或暂停期间将 SlotKind.TASK 持续置顶显示
        boolean prevRotate = RtsConfig.uiIslandRotate;
        try {
            RtsConfig.uiIslandRotate = true;
            MuoniumIslandBridge.setLockedPage(null);

            List<MuoniumIslandBridge.SlotKind> activeSlotsNoMusic =
                    MuoniumIslandBridge.resolveSlotOrder(true, false, true);
            List<MuoniumIslandBridge.SlotKind> activeSlotsWithMusic =
                    MuoniumIslandBridge.resolveSlotOrder(true, true, true);
            assertEquals(Collections.singletonList(MuoniumIslandBridge.SlotKind.TASK), activeSlotsNoMusic);
            assertEquals(Collections.singletonList(MuoniumIslandBridge.SlotKind.TASK), activeSlotsWithMusic);

            // 在任意轮播时间戳下，进行中/已暂停的任务绝不会被 FPS/时钟状态页遮盖
            long[] timestamps = { 0L, 1000L, 4499L, 4500L, 6000L, 9500L, 14000L };
            for (long t : timestamps) {
                assertEquals(MuoniumIslandBridge.RotationPage.RTS_QUEUE,
                        MuoniumIslandBridge.currentActivePage(t, false, true),
                        "Running/paused task must stay pinned on RTS_QUEUE at t=" + t);
                assertEquals(MuoniumIslandBridge.RotationPage.RTS_QUEUE,
                        MuoniumIslandBridge.currentActivePage(t, true, true),
                        "Running/paused task must stay pinned on RTS_QUEUE with music at t=" + t);
            }

            // 空闲状态下仍正常按 STATUS -> (NOW_PLAYING) -> TASK 顺序轮播
            assertEquals(2, MuoniumIslandBridge.resolveSlotOrder(false, false, true).size());
            assertEquals(3, MuoniumIslandBridge.resolveSlotOrder(false, true, true).size());
        } finally {
            RtsConfig.uiIslandRotate = prevRotate;
            MuoniumIslandBridge.setLockedPage(null);
        }

        // 3. Builder3DHud 要求按住 Ctrl+[ / Ctrl+] 才切换主题，并清晰格式化投影进度与失败原因
        assertFalse(Builder3DHud.HudLogic.shouldCycleThemeOnBracketKey('[', 26, false),
                "Plain '[' must NOT hijack BuilderScreen camera sensitivity");
        assertFalse(Builder3DHud.HudLogic.shouldCycleThemeOnBracketKey(']', 27, false),
                "Plain ']' must NOT hijack BuilderScreen camera sensitivity");
        assertTrue(Builder3DHud.HudLogic.shouldCycleThemeOnBracketKey((char) 27, 26, true),
                "Ctrl+[ (LWJGL control char + keyCode 26) must cycle theme backward");
        assertTrue(Builder3DHud.HudLogic.shouldCycleThemeOnBracketKey(']', 27, true),
                "Ctrl+] must cycle theme forward");
        assertEquals(-1, Builder3DHud.HudLogic.themeCycleDirection((char) 27, 26));
        assertEquals(1, Builder3DHud.HudLogic.themeCycleDirection((char) 29, 27));

        String failedLine = Builder3DHud.HudLogic.formatProjectionStatusLine(
                "(12, 65, -8)", "北 (N)", "FAILED", "周围无实体支撑方块");
        assertTrue(failedLine.startsWith("失败: 周围无实体支撑方块"),
                "Failed projection line must lead with failure reason, got: " + failedLine);
        String craftingLine = Builder3DHud.HudLogic.formatProjectionStatusLine(
                "(0, 64, 0)", "东 (E)", "CRAFTING", "组装机加工中");
        assertTrue(craftingLine.contains("合成: 组装机加工中") && craftingLine.contains("东 (E)"));

        // 4. LiquidWidgets 滚轮默认步进 4 行、按住 Shift 步进 10 行，并兼容 lwjgl3ify 的 ±1 小刻度事件
        assertEquals(4, LiquidWidgets.WHEEL_ROWS_PER_NOTCH);
        assertEquals(10, LiquidWidgets.WHEEL_ROWS_SHIFT_PER_NOTCH);
        LiquidWidgets ui = new LiquidWidgets();
        ui.beginFrame();
        ui.registerScrollRegion("long_list", 10, 10, 200, 300, 100, 10); // maxScroll = 90
        assertTrue(ui.handleMouseWheel(50, 50, -120, false));
        assertEquals(4, ui.getScrollOffset("long_list"), "Normal wheel down must scroll 4 rows");
        assertTrue(ui.handleMouseWheel(50, 50, -120, true));
        assertEquals(14, ui.getScrollOffset("long_list"), "Shift+wheel down must scroll +10 rows");
        assertTrue(ui.handleMouseWheel(50, 50, 120, false));
        assertEquals(10, ui.getScrollOffset("long_list"), "Normal wheel up must scroll -4 rows");
        assertTrue(ui.handleMouseWheel(50, 50, 120, true));
        assertEquals(0, ui.getScrollOffset("long_list"), "Shift+wheel up must scroll -10 rows and clamp at 0");
        // lwjgl3ify 传入的 ±1 / ±3 滚轮增量绝不能被除以 120 衰减吞掉！
        assertEquals(1.0D, AreaBoxSelection.normalizeWheelScrollNotches(1), 1e-9);
        assertEquals(-1.0D, AreaBoxSelection.normalizeWheelScrollNotches(-1), 1e-9);
        assertEquals(3.0D, AreaBoxSelection.normalizeWheelScrollNotches(3), 1e-9);
        assertEquals(1.0D, AreaBoxSelection.normalizeWheelScrollNotches(120), 1e-9);
        assertEquals(-2.0D, AreaBoxSelection.normalizeWheelScrollNotches(-240), 1e-9);
    }

    @Test
    void steamBoilerMissingPlanReportsFinalBrassAndIronIngotsInsteadOfIntermediatePlates() {
        ItemKey steamBoiler = ItemKey.of("gregtech:gt.blockmachines", 101, "小型蒸汽锅炉");
        ItemKey railcraftBrassPlate = ItemKey.of("Railcraft:part.plate", 3, "黄铜板 (RC)");
        ItemKey gtBrassPlate = ItemKey.of("gregtech:gt.metaitem.01", 17301, "黄铜板");
        ItemKey gtIronPlate = ItemKey.of("gregtech:gt.metaitem.01", 17032, "铁板");
        ItemKey brassIngot = ItemKey.of("gregtech:gt.metaitem.01", 11301, "黄铜锭");
        ItemKey brassNugget = ItemKey.of("gregtech:gt.metaitem.01", 9301, "黄铜粒");
        ItemKey brassBlock = ItemKey.of("gregtech:gt.blockmetal", 3, "黄铜块");
        ItemKey ironIngot = ItemKey.of("minecraft:iron_ingot", 0, "铁锭");
        ItemKey ironNugget = ItemKey.of("gregtech:gt.metaitem.01", 9032, "铁粒");
        ItemKey hammer = ItemKey.of("gregtech:gt.metatool.01", 12, "铁锤");
        ItemKey furnace = ItemKey.of("minecraft:furnace", 0, "熔炉");
        ItemKey cobble = ItemKey.of("minecraft:cobblestone", 0, "圆石");

        java.util.Map<String, java.util.List<RecipeStep>> db = new java.util.LinkedHashMap<>();
        // 蒸汽锅炉配方：5x 黄铜板矿辞（铁路模组不可合成版排第 1，GT 可合成版排第 2！）+ 2x 铁板 + 1x 熔炉
        db.put(steamBoiler.canonicalKey(), java.util.Collections.singletonList(new RecipeStep(
                "craft:boiler", com.gtnhrts.production.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                java.util.Arrays.asList(
                        IngredientSpec.consumedAny(
                                java.util.Arrays.asList(railcraftBrassPlate, gtBrassPlate), 5, "黄铜板"),
                        IngredientSpec.consumed(gtIronPlate, 2),
                        IngredientSpec.consumed(furnace, 1)
                ),
                java.util.Collections.emptyList(), true, steamBoiler, 1, java.util.Collections.emptyList()
        )));
        // GT 黄铜板：2x 黄铜锭 + 锻造锤 -> 1x 黄铜板
        db.put(gtBrassPlate.canonicalKey(), java.util.Collections.singletonList(new RecipeStep(
                "craft:brass_plate", com.gtnhrts.production.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                java.util.Arrays.asList(
                        IngredientSpec.consumed(brassIngot, 2),
                        com.gtnhrts.production.recipe.IngredientSpec.tool(java.util.Collections.singletonList(hammer), "Hammer")
                ),
                java.util.Collections.emptyList(), true, gtBrassPlate, 1, java.util.Collections.emptyList()
        )));
        // GT 铁板：2x 铁锭 + 锻造锤 -> 1x 铁板
        db.put(gtIronPlate.canonicalKey(), java.util.Collections.singletonList(new RecipeStep(
                "craft:iron_plate", com.gtnhrts.production.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                java.util.Arrays.asList(
                        IngredientSpec.consumed(ironIngot, 2),
                        com.gtnhrts.production.recipe.IngredientSpec.tool(java.util.Collections.singletonList(hammer), "Hammer")
                ),
                java.util.Collections.emptyList(), true, gtIronPlate, 1, java.util.Collections.emptyList()
        )));
        // 熔炉：8x 圆石 -> 1x 熔炉
        db.put(furnace.canonicalKey(), java.util.Collections.singletonList(new RecipeStep(
                "craft:furnace", com.gtnhrts.production.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                java.util.Collections.singletonList(IngredientSpec.consumed(cobble, 8)),
                java.util.Collections.emptyList(), true, furnace, 1, java.util.Collections.emptyList()
        )));
        // 金属锭上的拆合陷阱配方（9 粒 -> 1 锭，1 块 -> 9 锭）：绝不能把缺失的黄铜锭/铁锭继续展开成粒或块！
        db.put(brassIngot.canonicalKey(), java.util.Arrays.asList(
                new com.gtnhrts.production.recipe.RecipeStep("craft:brass_from_nuggets", com.gtnhrts.production.recipe.RecipeStep.Kind.CRAFTING_3X3,
                        "vanilla:crafting_table", 0, -1, 1,
                        java.util.Collections.singletonList(IngredientSpec.consumed(brassNugget, 9)),
                        java.util.Collections.emptyList(), true, brassIngot, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.production.recipe.RecipeStep("craft:brass_from_block", com.gtnhrts.production.recipe.RecipeStep.Kind.CRAFTING_2X2,
                        "vanilla:crafting_table", 0, -1, 1,
                        java.util.Collections.singletonList(IngredientSpec.consumed(brassBlock, 1)),
                        java.util.Collections.emptyList(), false, brassIngot, 9, java.util.Collections.emptyList())
        ));
        db.put(ironIngot.canonicalKey(), java.util.Collections.singletonList(
                new com.gtnhrts.production.recipe.RecipeStep("craft:iron_from_nuggets", com.gtnhrts.production.recipe.RecipeStep.Kind.CRAFTING_3X3,
                        "vanilla:crafting_table", 0, -1, 1,
                        java.util.Collections.singletonList(IngredientSpec.consumed(ironNugget, 9)),
                        java.util.Collections.emptyList(), true, ironIngot, 1, java.util.Collections.emptyList())
        ));

        java.util.Map<ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(hammer, 1);
        stock.put(cobble, 16);
        stock.put(ironIngot, 1); // 玩家手头已有 1 个铁锭 -> 还需补充 4 - 1 = 3 个铁锭！

        java.util.List<WorldStation> stations = java.util.Collections.singletonList(
                com.gtnhrts.world.WorldStation.craftingStation(new com.gtnhrts.world.BlockPos3(0, 64, 0), "工作台")
        );
        IRecipeSource src = k -> db.getOrDefault(k.canonicalKey(), java.util.Collections.emptyList());

        ProductionPlan plan = ProductionPlanner.plan(
                steamBoiler, 1, stock, stations, src);
        assertFalse(plan.success);
        // 缺料清单必须精准报告缺少“黄铜锭 x10”与“铁锭 x3” —— 绝不能误报成黄铜板、铁板、黄铜粒或黄铜块！
        java.util.Map<ItemKey, Integer> missingMap = new java.util.LinkedHashMap<>();
        for (ProductionPlan.MissingRequirement mr : plan.missing) {
            missingMap.put(mr.item, mr.missingCount);
        }
        assertEquals(Integer.valueOf(10), missingMap.get(brassIngot), "Must report 10 missing Brass Ingots: " + plan.missing);
        assertEquals(Integer.valueOf(3), missingMap.get(ironIngot), "Must report net 3 missing Iron Ingots (4 needed - 1 in stock): " + plan.missing);
        assertFalse(missingMap.containsKey(gtBrassPlate) || missingMap.containsKey(railcraftBrassPlate),
                "Must NOT report intermediate Brass Plate as missing: " + plan.missing);
        assertFalse(missingMap.containsKey(gtIronPlate),
                "Must NOT report intermediate Iron Plate as missing: " + plan.missing);
        assertTrue(plan.summary.contains("黄铜锭") && plan.summary.contains("铁锭"),
                "Plan summary must show final missing Brass & Iron Ingots: " + plan.summary);
        assertFalse(plan.summary.contains("黄铜板") || plan.summary.contains("铁板"),
                "Plan summary must NOT show intermediate Plates: " + plan.summary);
    }

    private static String readUtf8(String relPath) throws Exception {
        Path p = Paths.get(relPath);
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    @Test
    public void arcFurnaceRechecksChangedStockOnlyAfterProgress() {
        // 钢粉用料在第 24 道工序后已不够。按新库存走剩余工序，不能从头重做。
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldReplanInputStall(true, true, 0));
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldReplanInputStall(true, true, 1));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldReplanInputStall(true, false, 1));
    }

    @Test
    public void inputReplanningDoesNotOverrideEquipmentFailuresOrExhaustedBudgets() {
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldReplanInputStall(false, true, 0));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldReplanInputStall(true, false, 0));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldReplanInputStall(true, true, 12));
    }

    @Test
    public void longOrderRecoversDistinctGuiFailuresOnlyAfterRealProgress() {
        String closed = "Storage GUI closed unexpectedly";
        String timedOut = "Timed out opening GUI of 工作台 @(0,0,0)";
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(closed, 0, false));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(closed, 1, false));
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(timedOut, 1, true));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(closed, 2, false));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(closed, 12, true));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed("Missing base material", 1, true));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(null, 1, true));
    }
}
