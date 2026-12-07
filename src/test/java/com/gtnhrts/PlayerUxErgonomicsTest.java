package com.gtnhrts;

import com.gtnhrts.api.ui.CraftingUiApi;
import com.gtnhrts.client.AutoInputGuard;
import com.gtnhrts.execution.ProductionJob;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.hud.RtsHudOverlay;
import com.gtnhrts.nei.NeiBridge;
import com.gtnhrts.nei.RtsRecipeButtonHandler;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ProductionQueue;
import com.gtnhrts.ui.island.MuoniumIslandBridge;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.ui.screen.LiquidOverlays;
import com.gtnhrts.ui.screen.LiquidWidgets;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless regression suite verifying all player UX &amp; ergonomics fixes
 * (zero {@code net.minecraft.*} or {@code org.lwjgl.*} class loading).
 */
public class PlayerUxErgonomicsTest {

    @Test
    void pauseResumeSnapshotEmergencyStopAndChainFetchPolicies() throws Exception {
        // 1. ActiveJobSnapshot exposes userPaused, furnaceSuspended, furnaceReadyForResume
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

        // 2. Emergency Stop (notify=true) pauses Auto-Build / Auto-Demolish; internal stopAll(false) never does
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoBuildOnStop(true, true, true, 5));
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoBuildOnStop(true, false, true, 3),
                "Emergency stop between two projections must also pause auto-build");
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoBuildOnStop(true, false, true, 0),
                "Empty projection queue should not flip auto-build toggle unnecessarily");
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoBuildOnStop(false, true, true, 5),
                "Internal stopAll(false) must NOT disable auto-build");

        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoDemolishOnStop(true, true, true, 4));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldPauseAutoDemolishOnStop(false, true, true, 4));

        // 3. GUI-closed unexpected container close triggers once-only auto-replan/recovery
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Failed: Crafting station GUI closed during grid fill", 0));
        assertTrue(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Storage GUI closed unexpectedly", 0));
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Storage GUI closed unexpectedly", 1),
                "Second GUI-closed failure must stop instead of looping infinitely");
        assertFalse(TaskManager.StopAndRecoveryPolicy.shouldAutoReplanGuiClosed(
                "Missing base material", 0));

        // 4. Projection nearby chest chaining widened from 6 stops / 10m to 8 stops / 14m (196.0 sq)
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

        // 5. Source-level guards for non-destructive UI pause/resume & TaskManager bug fixes
        String tmSrc = readUtf8("src/main/java/com/gtnhrts/execution/TaskManager.java");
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
        // 1. Bot-driven container key classification: Esc & P pause safely, Shift+P hard-stops, E is blocked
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

        // 2. WatchLockPauseTracker saves and restores original pauseOnLostFocus (both true and false)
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

        // 3. Throttled WASD hint during auto-walk
        assertTrue(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(true, false, true, 10_000L, 0L));
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(true, false, true, 12_000L, 10_000L),
                "Hint must throttle within 5s cooldown");
        assertTrue(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(true, false, true, 15_000L, 10_000L),
                "Hint may fire again after 5s cooldown");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(true, true, true, 20_000L, 0L),
                "Never show WASD walk hint when a GUI screen is open");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldShowWasdAutoWalkHint(false, false, true, 20_000L, 0L));

        // 4. MixinMinecraft allowUserInput guard: NEVER force true on GuiChat, GuiIngameMenu, GuiInventory, NEI GuiRecipe, or RTS screens
        String[] blockedScreens = {
                "net.minecraft.client.gui.GuiChat",
                "net.minecraft.client.gui.GuiIngameMenu",
                "net.minecraft.client.gui.inventory.GuiInventory",
                "net.minecraft.client.gui.inventory.GuiContainerCreative",
                "codechicken.nei.recipe.GuiCraftingRecipe",
                "codechicken.nei.recipe.GuiUsageRecipe",
                "com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen",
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

        // 5. MixinKeyBinding / MixinGameSettings synthetic Sneak guard in interactive GUIs
        assertTrue(AutoInputGuard.ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(true, true, true, true),
                "Synthetic Baritone Sneak MUST be suppressed when an interactive GUI (NEI/Inventory) is open");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(true, false, true, true),
                "Flight/Jump/Forward keys remain active while pathing");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(true, true, false, false),
                "In-world Sneak remains active when no screen is open");
        assertFalse(AutoInputGuard.ScreenLockPolicy.shouldSuppressSyntheticKeyInGui(true, true, true, false),
                "Bot-driven non-interactive container keeps Baritone state intact");
    }

    @Test
    void neiRightClickUsageRecipeButtonBoundsAndQuantityPickerEnterAndWheel() throws Exception {
        // 1. NEI sidebar right-click opens Usage ("usage"), NOT duplicate Left-Click ("item")
        assertEquals("usage", NeiBridge.SidebarClickPolicy.rightClickRecipeMode());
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

        String neiSrc = readUtf8("src/main/java/com/gtnhrts/nei/NeiBridge.java");
        assertTrue(neiSrc.contains("GuiUsageRecipe.openRecipeGui("),
                "NeiBridge.onMouseUp right-click must call GuiUsageRecipe.openRecipeGui");

        // 2. RtsRecipeButton bounds check, Shift=1 / Ctrl=1 stack quick-craft, and tooltip localization
        assertTrue(com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(100, 50, 100, 50, 12, 12));
        assertTrue(com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(111, 61, 100, 50, 12, 12));
        assertFalse(com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(99, 50, 100, 50, 12, 12));
        assertFalse(com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(112, 50, 100, 50, 12, 12),
                "Releasing mouse outside [R] button must NOT trigger crafting");
        assertFalse(com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.isInsideBounds(105, 62, 100, 50, 12, 12));

        assertEquals(0, com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(false, false, 64));
        assertEquals(1, com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(true, false, 64),
                "Shift+Left-Click must craft 1 item immediately");
        assertEquals(64, com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(false, true, 64),
                "Ctrl+Left-Click must craft 1 stack (64) immediately");
        assertEquals(16, com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.quickCraftCount(false, true, 16),
                "Ctrl+Left-Click on 16-stack item crafts 1 stack (16)");
        assertEquals("左键: 选数进配方树 | Shift+左键: 立即合成1个 | Ctrl+左键: 立即合成1组",
                com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.TOOLTIP_HINT_ZH);

        String zhLang = readUtf8("src/main/resources/assets/gtnhrts/lang/zh_CN.lang");
        assertTrue(zhLang.contains("gui.gtnhrts.nei_btn.add_desc=" + com.gtnhrts.nei.RtsRecipeButtonHandler.ButtonPolicy.TOOLTIP_HINT_ZH));

        // 3. Quantity Picker: Plain Enter -> OPEN_RECIPE_TREE, Shift+Enter -> START_IMMEDIATELY, Ctrl+Enter -> QUEUE_ONLY, and Mouse Wheel (±1 / ±8 / ±64)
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
        assertEquals(8, LiquidOverlays.QuantityMath.wheelStepDelta(120, true, false));
        assertEquals(-8, LiquidOverlays.QuantityMath.wheelStepDelta(-120, true, false));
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
        overlays.scroll(120, true, false);   // Shift+Wheel +8 -> 10
        assertEquals("10", overlays.getQuantityInputValue());
        overlays.scroll(120, false, true);   // Ctrl+Wheel +64 -> 74
        assertEquals("74", overlays.getQuantityInputValue());
        overlays.scroll(-120, true, false);  // Shift+Wheel -8 -> 66
        assertEquals("66", overlays.getQuantityInputValue());
        overlays.scroll(-120, false, true);  // Ctrl+Wheel -64 -> 2
        assertEquals("2", overlays.getQuantityInputValue());
        overlays.scroll(-240, false, false); // -2 -> clamps at 1
        assertEquals("1", overlays.getQuantityInputValue());
        overlays.close(ui);

        // 4. End-to-end headless check: typing quantity + pressing plain Enter queues item, selects it, pins machine, & closes modal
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
        assertEquals(1, ProductionQueue.get().size());
        assertEquals(0, ProductionQueue.get().getSelectedIndex());
        assertEquals(16, ProductionQueue.get().getSelectedEntry().getCount());
        assertEquals("gt.recipe.extruder", ProductionQueue.get().getSelectedEntry().getPinnedRecipeOverride());
        assertTrue(toastCapture[0].contains("配方树") || toastCapture[0].contains("Recipe Tree"),
                "Plain Enter toast must indicate opening Recipe Tree, got: " + toastCapture[0]);
        ProductionQueue.get().clear();
        ProductionQueue.get().clearPinnedRecipes();
    }

    @Test
    void islandTonePreservationTaskSlotPinningBuilder3DAndSmoothScrollChecks() {
        // 1. Dynamic Island tone preservation: RtsHudOverlay never overwrites active "err"/"ok"/"warn" with "info"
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

        // 2. MuoniumIslandBridge.resolveSlotOrder keeps SlotKind.TASK pinned continuously while running or paused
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

            // Across all carousel timestamps, active/paused task never hides behind STATUS (FPS/Clock)
            long[] timestamps = { 0L, 1000L, 4499L, 4500L, 6000L, 9500L, 14000L };
            for (long t : timestamps) {
                assertEquals(MuoniumIslandBridge.RotationPage.RTS_QUEUE,
                        MuoniumIslandBridge.currentActivePage(t, false, true),
                        "Running/paused task must stay pinned on RTS_QUEUE at t=" + t);
                assertEquals(MuoniumIslandBridge.RotationPage.RTS_QUEUE,
                        MuoniumIslandBridge.currentActivePage(t, true, true),
                        "Running/paused task must stay pinned on RTS_QUEUE with music at t=" + t);
            }

            // Idle slot order still rotates STATUS -> (NOW_PLAYING) -> TASK
            assertEquals(2, MuoniumIslandBridge.resolveSlotOrder(false, false, true).size());
            assertEquals(3, MuoniumIslandBridge.resolveSlotOrder(false, true, true).size());
        } finally {
            RtsConfig.uiIslandRotate = prevRotate;
            MuoniumIslandBridge.setLockedPage(null);
        }

        // 3. Builder3DHud requires Ctrl+[ / Ctrl+] for theme cycling and formats projection status/failure clearly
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

        // 4. LiquidWidgets wheel scroll steps 4 rows normally and 10 rows with Shift, plus lwjgl3ify ±1 notch support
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
        // lwjgl3ify ±1 / ±3 wheel events must NOT be attenuated by 120x!
        assertEquals(1.0D, com.gtnhrts.projection.AreaBoxSelection.normalizeWheelScrollNotches(1), 1e-9);
        assertEquals(-1.0D, com.gtnhrts.projection.AreaBoxSelection.normalizeWheelScrollNotches(-1), 1e-9);
        assertEquals(3.0D, com.gtnhrts.projection.AreaBoxSelection.normalizeWheelScrollNotches(3), 1e-9);
        assertEquals(1.0D, com.gtnhrts.projection.AreaBoxSelection.normalizeWheelScrollNotches(120), 1e-9);
        assertEquals(-2.0D, com.gtnhrts.projection.AreaBoxSelection.normalizeWheelScrollNotches(-240), 1e-9);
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

        java.util.Map<String, java.util.List<com.gtnhrts.recipe.RecipeStep>> db = new java.util.LinkedHashMap<>();
        // Steam Boiler: 5x ore:plateBrass ([Railcraft uncraftable first, GT craftable second!]) + 2x Iron Plate + 1x Furnace
        db.put(steamBoiler.canonicalKey(), java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "craft:boiler", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumedAny(
                                java.util.Arrays.asList(railcraftBrassPlate, gtBrassPlate), 5, "黄铜板"),
                        com.gtnhrts.recipe.IngredientSpec.consumed(gtIronPlate, 2),
                        com.gtnhrts.recipe.IngredientSpec.consumed(furnace, 1)
                ),
                java.util.Collections.emptyList(), true, steamBoiler, 1, java.util.Collections.emptyList()
        )));
        // GT Brass Plate: 2x Brass Ingot + Hammer -> 1x Brass Plate
        db.put(gtBrassPlate.canonicalKey(), java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "craft:brass_plate", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(brassIngot, 2),
                        com.gtnhrts.recipe.IngredientSpec.tool(java.util.Collections.singletonList(hammer), "Hammer")
                ),
                java.util.Collections.emptyList(), true, gtBrassPlate, 1, java.util.Collections.emptyList()
        )));
        // GT Iron Plate: 2x Iron Ingot + Hammer -> 1x Iron Plate
        db.put(gtIronPlate.canonicalKey(), java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "craft:iron_plate", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                java.util.Arrays.asList(
                        com.gtnhrts.recipe.IngredientSpec.consumed(ironIngot, 2),
                        com.gtnhrts.recipe.IngredientSpec.tool(java.util.Collections.singletonList(hammer), "Hammer")
                ),
                java.util.Collections.emptyList(), true, gtIronPlate, 1, java.util.Collections.emptyList()
        )));
        // Furnace: 8x Cobblestone -> 1x Furnace
        db.put(furnace.canonicalKey(), java.util.Collections.singletonList(new com.gtnhrts.recipe.RecipeStep(
                "craft:furnace", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3, "vanilla:crafting_table", 0, -1, 1,
                java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(cobble, 8)),
                java.util.Collections.emptyList(), true, furnace, 1, java.util.Collections.emptyList()
        )));
        // Trap recipes on Ingots (9x Nugget -> 1x Ingot, 1x Block -> 9x Ingot): must NOT expand Brass/Iron Ingot into Nuggets/Blocks!
        db.put(brassIngot.canonicalKey(), java.util.Arrays.asList(
                new com.gtnhrts.recipe.RecipeStep("craft:brass_from_nuggets", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                        "vanilla:crafting_table", 0, -1, 1,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(brassNugget, 9)),
                        java.util.Collections.emptyList(), true, brassIngot, 1, java.util.Collections.emptyList()),
                new com.gtnhrts.recipe.RecipeStep("craft:brass_from_block", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_2X2,
                        "vanilla:crafting_table", 0, -1, 1,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(brassBlock, 1)),
                        java.util.Collections.emptyList(), false, brassIngot, 9, java.util.Collections.emptyList())
        ));
        db.put(ironIngot.canonicalKey(), java.util.Collections.singletonList(
                new com.gtnhrts.recipe.RecipeStep("craft:iron_from_nuggets", com.gtnhrts.recipe.RecipeStep.Kind.CRAFTING_3X3,
                        "vanilla:crafting_table", 0, -1, 1,
                        java.util.Collections.singletonList(com.gtnhrts.recipe.IngredientSpec.consumed(ironNugget, 9)),
                        java.util.Collections.emptyList(), true, ironIngot, 1, java.util.Collections.emptyList())
        ));

        java.util.Map<ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
        stock.put(hammer, 1);
        stock.put(cobble, 16);
        stock.put(ironIngot, 1); // Player already has 1 Iron Ingot -> needs 4 - 1 = 3 more Iron Ingots!

        java.util.List<com.gtnhrts.world.WorldStation> stations = java.util.Collections.singletonList(
                com.gtnhrts.world.WorldStation.craftingStation(new com.gtnhrts.baritone.api.BlockPos3(0, 64, 0), "工作台")
        );
        com.gtnhrts.recipe.IRecipeSource src = k -> db.getOrDefault(k.canonicalKey(), java.util.Collections.emptyList());

        com.gtnhrts.recipe.ProductionPlan plan = com.gtnhrts.recipe.ProductionPlanner.plan(
                steamBoiler, 1, stock, stations, src);
        assertFalse(plan.success);
        // Must report missing 黄铜锭 x10 and 铁锭 x3 — NEVER 黄铜板, 铁板, 黄铜粒, or 黄铜块!
        java.util.Map<ItemKey, Integer> missingMap = new java.util.LinkedHashMap<>();
        for (com.gtnhrts.recipe.ProductionPlan.MissingRequirement mr : plan.missing) {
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
}
