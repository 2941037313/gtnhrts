package com.gtnhrts;

import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.projection.AreaBoxSelection;
import com.gtnhrts.projection.DemolitionManager;
import com.gtnhrts.projection.GhostProjection;
import com.gtnhrts.projection.ProjectionManager;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.rtsbuilding.rtsbuilding.client.service.CameraOrbitService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure-Java headless JUnit 5 verification suite for Round-2 Slice 5:
 * 3D Builder HUD ergonomics, cross-manager {@code Ctrl+Z} undo sequence &amp; {@code clearAll()} recovery,
 * dimension isolation ({@code 0} vs {@code -1} vs {@code 180}), {@link AreaBoxSelection} right-click cancel
 * &amp; multi-notch / {@code Alt+Wheel} math, guarded clear-all confirmation, and per-frame smooth camera motion.
 *
 * <p>Strictly zero {@code net.minecraft.*} or {@code org.lwjgl.*} imports.</p>
 */
class Round2Builder3DCameraAndUndoTest {

    @BeforeEach
    void resetManagersBefore() {
        ProjectionManager.get().resetForWorldUnload();
        DemolitionManager.get().resetForWorldUnload();
    }

    @AfterEach
    void resetManagersAfter() {
        ProjectionManager.get().resetForWorldUnload();
        DemolitionManager.get().resetForWorldUnload();
    }

    @Test
    void demolitionUndoStackSupportsAddBatchAndClearAllRestoreWithWorldUnloadReset() {
        DemolitionManager dm = DemolitionManager.get();
        assertEquals(0, dm.size());
        assertEquals(0, dm.getUndoCount());
        assertEquals(0L, dm.getLastUndoableSeq());

        // Clearing an already-empty queue must NOT push a phantom undo entry
        dm.clearAll();
        assertEquals(0, dm.getUndoCount());
        assertFalse(dm.undoLastAction());

        // Step 1: Add single target, then batch of 2 targets
        BlockPos3 p1 = new BlockPos3(10, 64, 10);
        BlockPos3 p2 = new BlockPos3(11, 64, 10);
        BlockPos3 p3 = new BlockPos3(12, 65, 10);

        dm.addTargetInDimension(0, p1, "Cobble", false);
        long seqAfterSingle = dm.getLastUndoableSeq();
        assertTrue(seqAfterSingle > 0L);

        int batchAdded = dm.addTargetsBatch(null, Arrays.asList(p2, p3), "WallBatch", false);
        assertEquals(2, batchAdded);
        assertEquals(3, dm.size());
        assertEquals(2, dm.getUndoCount());
        assertTrue(dm.getLastUndoableSeq() > seqAfterSingle);

        // Step 2: Accidental clearAll() snapshots all 3 targets into a RESTORE undo entry!
        dm.clearAll();
        assertEquals(0, dm.size(), "clearAll() must empty active demolition targets");
        assertEquals(3, dm.getUndoCount(), "clearAll() on non-empty queue must push RESTORE undo action");

        // Step 3: Ctrl+Z (undoLastAction) restores all 3 cleared targets!
        assertTrue(dm.undoLastAction(), "undoLastAction must recover clearAll() via UndoKind.RESTORE");
        assertEquals(3, dm.size());
        assertNotNull(dm.getTarget(0, p1));
        assertNotNull(dm.getTarget(0, p2));
        assertNotNull(dm.getTarget(0, p3));

        // Step 4: Next undo (via undoLastAdd alias) pops the 2-block batch ADD, leaving p1
        assertTrue(dm.undoLastAdd());
        assertEquals(1, dm.size());
        assertNotNull(dm.getTarget(0, p1));
        assertNull(dm.getTarget(0, p2));
        assertNull(dm.getTarget(0, p3));

        // Step 5: Next undo pops the initial single ADD, leaving queue completely empty
        assertTrue(dm.undoLastAction());
        assertEquals(0, dm.size());
        assertEquals(0, dm.getUndoCount());
        assertEquals(0L, dm.getLastUndoableSeq());

        // Step 6: resetForWorldUnload wipes both targets and undo history cleanly
        dm.addTargetInDimension(0, p1, "Stone", false);
        assertEquals(1, dm.size());
        assertEquals(1, dm.getUndoCount());
        dm.resetForWorldUnload();
        assertEquals(0, dm.size());
        assertEquals(0, dm.getUndoCount());
        assertEquals(0L, dm.getLastUndoableSeq());
    }

    @Test
    void crossManagerCtrlZUndoRoutesByMonotonicSequenceToolPriorityAndFallback() {
        ProjectionManager pm = ProjectionManager.get();
        DemolitionManager dm = DemolitionManager.get();
        ItemKey casingKey = ItemKey.of("gregtech:gt.blockcasings", 0, "ULV Machine Casing");

        // Interleave actions: Proj #1 -> Demo #2 -> Demo #3 -> Proj #4
        GhostProjection gp1 = new GhostProjection(new BlockPos3(0, 64, 0), casingKey, "Base", 0);
        pm.addProjectionUndoableHeadless(gp1);
        long s1 = pm.getLastUndoableSeq();

        dm.addTargetInDimension(0, new BlockPos3(5, 64, 5), "OldPipe1", false);
        long s2 = dm.getLastUndoableSeq();

        dm.addTargetInDimension(0, new BlockPos3(5, 65, 5), "OldPipe2", false);
        long s3 = dm.getLastUndoableSeq();

        GhostProjection gp2 = new GhostProjection(new BlockPos3(1, 64, 0), casingKey, "Base", 0);
        pm.addProjectionUndoableHeadless(gp2);
        long s4 = pm.getLastUndoableSeq();

        assertTrue(s1 < s2 && s2 < s3 && s3 < s4,
                "Shared monotonic undo sequence must strictly increase across managers");

        // Tool=DEMOLISH or Drawer=demo forces Demolition priority even though Projection s4 > s3
        assertTrue(Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst("DEMOLISH", null, s4, s3));
        assertTrue(Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst("SINGLE", "demo", s4, s3));
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.DEMOLITION,
                Builder3DHud.UndoRoutingPolicy.selectTarget("DEMOLISH", null, pm.getUndoCount(), s4, dm.getUndoCount(), s3));

        // In neutral mode (Tool=SINGLE, Drawer=null), Ctrl+Z unwinds in exact reverse chronological order:
        // 1st Ctrl+Z: s4 > s3 -> undoes Proj #4 (gp2)
        boolean pref1 = Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst(
                "SINGLE", null, pm.getLastUndoableSeq(), dm.getLastUndoableSeq());
        assertFalse(pref1);
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.PROJECTION,
                Builder3DHud.UndoRoutingPolicy.executeWithFallback(pref1, pm::undoLastAction, dm::undoLastAction));
        assertEquals(1, pm.size());
        assertEquals(s1, pm.getLastUndoableSeq(), "Projection top sequence must reveal gp1's s1 after popping gp2");

        // 2nd Ctrl+Z: now dm (s3) > pm (s1) -> undoes Demo #3!
        boolean pref2 = Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst(
                "SINGLE", null, pm.getLastUndoableSeq(), dm.getLastUndoableSeq());
        assertTrue(pref2);
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.DEMOLITION,
                Builder3DHud.UndoRoutingPolicy.executeWithFallback(pref2, pm::undoLastAction, dm::undoLastAction));
        assertEquals(1, dm.size());
        assertEquals(s2, dm.getLastUndoableSeq(), "Demolition top sequence must reveal s2 after popping s3");

        // 3rd Ctrl+Z: dm (s2) > pm (s1) -> undoes Demo #2!
        boolean pref3 = Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst(
                "SINGLE", null, pm.getLastUndoableSeq(), dm.getLastUndoableSeq());
        assertTrue(pref3);
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.DEMOLITION,
                Builder3DHud.UndoRoutingPolicy.executeWithFallback(pref3, pm::undoLastAction, dm::undoLastAction));
        assertEquals(0, dm.size());
        assertEquals(0L, dm.getLastUndoableSeq());

        // Even if activeTool == DEMOLISH when Demolition undo stack is empty, Ctrl+Z falls back to Projection #1!
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.PROJECTION,
                Builder3DHud.UndoRoutingPolicy.selectTarget(
                        "DEMOLISH", "demo", pm.getUndoCount(), pm.getLastUndoableSeq(), dm.getUndoCount(), dm.getLastUndoableSeq()));
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.PROJECTION,
                Builder3DHud.UndoRoutingPolicy.executeWithFallback(true, pm::undoLastAction, dm::undoLastAction));
        assertEquals(0, pm.size());

        // Both stacks empty -> NONE
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.NONE,
                Builder3DHud.UndoRoutingPolicy.executeWithFallback(true, pm::undoLastAction, dm::undoLastAction));
    }

    @Test
    void dimensionIdIsolatesOverworldAndNetherProjectionsAndDemolitionsEvenAtIdenticalCoords() {
        ProjectionManager pm = ProjectionManager.get();
        DemolitionManager dm = DemolitionManager.get();
        BlockPos3 sharedPos = new BlockPos3(24, 70, -16);
        BlockPos3 feet = new BlockPos3(22, 70, -16);

        ItemKey overworldBrick = ItemKey.of("gregtech:gt.blockcasings", 1, "Bronze Plated Bricks");
        ItemKey netherBrick = ItemKey.of("minecraft:nether_brick", 0, "Nether Brick");

        // Legacy constructors default to Overworld (0)
        DemolitionManager.DemolitionTarget legacyDt = new DemolitionManager.DemolitionTarget(sharedPos, "Legacy");
        assertEquals(0, legacyDt.dimensionId);
        GhostProjection legacyGp = new GhostProjection(sharedPos, overworldBrick, null, null, "Legacy");
        assertEquals(0, legacyGp.dimensionId);
        assertEquals(-1, legacyGp.withDimension(-1).dimensionId);

        // Place projections at the EXACT SAME (24, 70, -16) in Overworld (0), Nether (-1), and Personal Dim (180)
        GhostProjection owProj = new GhostProjection(sharedPos, overworldBrick, "OW", 0);
        GhostProjection netherProj = new GhostProjection(sharedPos, netherBrick, "Nether", -1);
        GhostProjection pdimProj = new GhostProjection(new BlockPos3(30, 70, -16), overworldBrick, "PDim", 180);
        pm.addProjectionUndoableHeadless(owProj);
        pm.addProjectionUndoableHeadless(netherProj);
        pm.addProjectionUndoableHeadless(pdimProj);

        assertEquals(3, pm.size());
        assertEquals(1, pm.size(0));
        assertEquals(1, pm.size(-1));
        assertEquals(1, pm.size(180));
        assertFalse(pm.isEmpty(-1));
        assertTrue(pm.isEmpty(1), "The End (dim=1) has no projections");

        assertSame(owProj, pm.getProjection(0, sharedPos));
        assertSame(netherProj, pm.getProjection(-1, sharedPos));
        assertSame(owProj, pm.pickNextReadyProjection(0, feet, Collections.emptyMap()));
        assertSame(netherProj, pm.pickNextReadyProjection(-1, feet, Collections.emptyMap()));
        assertNull(pm.pickNextReadyProjection(1, feet, Collections.emptyMap()));

        List<GhostProjection> renderOw = new ArrayList<>();
        List<GhostProjection> renderNether = new ArrayList<>();
        pm.copyProjectionsTo(0, renderOw);
        pm.copyProjectionsTo(-1, renderNether);
        assertEquals(Collections.singletonList(owProj), renderOw);
        assertEquals(Collections.singletonList(netherProj), renderNether);
        assertEquals(1, pm.countQueuedFor(0, overworldBrick));
        assertEquals(0, pm.countQueuedFor(-1, overworldBrick));
        assertEquals(1, pm.countQueuedFor(-1, netherBrick));

        // Queue demolition targets at the EXACT SAME (24, 70, -16) in Overworld (0) and Nether (-1)
        DemolitionManager.DemolitionTarget owDem = dm.addTargetInDimension(0, sharedPos, "OverworldStone", false);
        DemolitionManager.DemolitionTarget netherDem = dm.addTargetInDimension(-1, sharedPos, "Netherrack", false);
        assertEquals(2, dm.size());
        assertEquals(1, dm.size(0));
        assertEquals(1, dm.size(-1));

        assertSame(owDem, dm.pickNextTarget(0, feet));
        assertSame(netherDem, dm.pickNextTarget(-1, feet));
        assertNull(dm.pickNextTarget(7, feet), "Twilight Forest (dim=7) must not pick Overworld/Nether targets");

        List<DemolitionManager.DemolitionTarget> demNetherList = new ArrayList<>();
        dm.copyTargetsTo(-1, demNetherList);
        assertEquals(Collections.singletonList(netherDem), demNetherList);

        // Removing Nether target leaves Overworld target at identical (x,y,z) 100% intact!
        dm.removeTarget(-1, sharedPos);
        assertNull(dm.getTarget(-1, sharedPos));
        assertSame(owDem, dm.getTarget(0, sharedPos));
    }

    @Test
    void areaBoxSelectionSupportsRightClickCancelMultiNotchAndAltWheelFourBlockSteps() {
        // Pure step math: multi-notch preservation & Alt ±4 multiplier
        assertEquals(0, AreaBoxSelection.computeWheelStep(0.0D, false));
        assertEquals(1, AreaBoxSelection.computeWheelStep(1.0D, false));
        assertEquals(-1, AreaBoxSelection.computeWheelStep(-1.0D, false));
        assertEquals(3, AreaBoxSelection.computeWheelStep(3.0D, false), "3 fast notches must step +3 blocks");
        assertEquals(-2, AreaBoxSelection.computeWheelStep(-2.0D, false), "-2 fast notches must step -2 blocks");
        assertEquals(4, AreaBoxSelection.computeWheelStep(1.0D, true), "Alt+Wheel 1 notch must step +4 blocks");
        assertEquals(-4, AreaBoxSelection.computeWheelStep(-1.0D, true), "Alt+Wheel -1 notch must step -4 blocks");
        assertEquals(12, AreaBoxSelection.computeWheelStep(3.0D, true), "Alt+Wheel 3 notches must step +12 blocks");

        AreaBoxSelection box = new AreaBoxSelection();
        assertFalse(box.cancelOnRightClick(1), "Right-click while IDLE is a no-op");

        // Corner 1 set -> Right-click cancels back to IDLE; Left-click (button 0) never cancels
        box.setCornerA(10, 64, 10);
        assertTrue(box.hasCornerA());
        assertFalse(box.cancelOnRightClick(0), "Left-click must NOT cancel active selection");
        assertTrue(box.hasCornerA());
        assertTrue(box.cancelOnRightClick(1), "Right-click must cancel CORNER_A_SET back to IDLE");
        assertTrue(box.isIdle());

        // Ready box -> Alt+Wheel top/bottom adjustment, then Right-Click cancel
        box.setCornerA(10, 64, 10);
        box.setCornerB(15, 66, 15);
        assertTrue(box.isReady());
        assertEquals(64, box.getMinY());
        assertEquals(66, box.getMaxY());

        assertTrue(box.adjustHeightFromScroll(2.0D, false, true), "Alt + 2 notches up adds +8 to maxY");
        assertEquals(74, box.getMaxY());
        assertEquals(64, box.getMinY());

        assertTrue(box.adjustHeightFromScroll(-1.0D, true, true), "Shift+Alt + 1 notch down subtracts 4 from minY");
        assertEquals(60, box.getMinY());
        assertEquals(74, box.getMaxY());

        assertTrue(box.cancelOnRightClick(1), "Right-click must cancel READY selection");
        assertTrue(box.isIdle());
        assertEquals(0L, box.getVolume());
    }

    @Test
    void clearAllConfirmationScrollRoutingAndRightClickHudPoliciesBehaveSafely() {
        // 1. ClearAllConfirmPolicy: <= 10 or Shift clears immediately; > 10 without Shift requires 2nd click within 3000ms
        Builder3DHud.ClearAllConfirmPolicy guard = new Builder3DHud.ClearAllConfirmPolicy();
        assertEquals("再点一次确认清空 (或按住Shift点击)", Builder3DHud.ClearAllConfirmPolicy.CONFIRM_PROMPT);

        assertTrue(guard.onClick(0, false, 1000L));
        assertTrue(guard.onClick(10, false, 1000L), "Queue of 10 clears immediately in 1 click");
        assertTrue(guard.onClick(25, true, 1000L), "Shift+Click bypasses confirmation even for >10 items");
        assertFalse(guard.isArmed(1000L));

        // 11 items without Shift at t=1000ms -> arms until t=4000ms
        assertFalse(guard.onClick(11, false, 1000L), "First click on 11 items without Shift must arm, not clear");
        assertTrue(guard.isArmed(1000L));
        assertTrue(guard.isArmed(4000L));
        assertFalse(guard.isArmed(4001L), "Confirmation window must expire after 3000ms");

        // Clicking after expiry (t=4500ms) re-arms instead of clearing!
        assertFalse(guard.onClick(11, false, 4500L));
        assertTrue(guard.isArmed(6000L));

        // Second click within 3000ms (t=6000ms) confirms and disarms!
        assertTrue(guard.onClick(11, false, 6000L));
        assertFalse(guard.isArmed(6000L));

        // 2. Scroll wheel routing order: areaBox NEVER steals wheel from modals, drawers/popovers, HUD chrome, or NEI!
        assertFalse(Builder3DHud.HudLogic.shouldAdjustAreaBoxWheel(true, false, false, true, true, true),
                "Modal overlay open must block areaBox wheel");
        assertFalse(Builder3DHud.HudLogic.shouldAdjustAreaBoxWheel(false, true, false, true, true, true),
                "Drawer / popover scroll (ui.handleMouseWheel) must win before areaBox");
        assertFalse(Builder3DHud.HudLogic.shouldAdjustAreaBoxWheel(false, false, true, true, true, true),
                "Cursor over HUD capsule/panel must not adjust areaBox");
        assertFalse(Builder3DHud.HudLogic.shouldAdjustAreaBoxWheel(false, false, false, false, true, true),
                "Cursor over NEI sidebars/search (!isWorldArea) must NEVER adjust areaBox");
        assertTrue(Builder3DHud.HudLogic.shouldAdjustAreaBoxWheel(false, false, false, true, true, true),
                "Cursor inside 3D world area with READY box adjusts areaBox height");

        // 3. Hotbar right-click slot clear & Demolish single-block right-click unmark predicates
        assertTrue(Builder3DHud.HudLogic.shouldClearHotbarSlotOnRightClick(1, false));
        assertFalse(Builder3DHud.HudLogic.shouldClearHotbarSlotOnRightClick(1, true),
                "Holding an item on cursor must not clear hotbar slot");
        assertFalse(Builder3DHud.HudLogic.shouldClearHotbarSlotOnRightClick(0, false));

        assertTrue(Builder3DHud.HudLogic.shouldUnmarkDemolishOnRightClick(1, "DEMOLISH", false));
        assertFalse(Builder3DHud.HudLogic.shouldUnmarkDemolishOnRightClick(0, "DEMOLISH", false));
        assertFalse(Builder3DHud.HudLogic.shouldUnmarkDemolishOnRightClick(1, "DEMOLISH", true));
        assertFalse(Builder3DHud.HudLogic.shouldUnmarkDemolishOnRightClick(1, "SINGLE", false));
    }

    @Test
    void perFrameCameraSmoothingEliminates20HzStairSteppingAndSourceGuardsHold() throws Exception {
        // Immediate 240fps frame (1/240s) responds on frame 1 instead of staying at 0 until next 20Hz tick!
        float[] first240Frame = CameraOrbitService.stepSmoothAxes(0.0F, 0.0F, 0.0F, 1.0F, -1.0F, 1.0F, 1.0F / 240.0F);
        assertTrue(first240Frame[0] > 0.02F, "240fps frame 1 must immediately accelerate forward > 0");
        assertTrue(first240Frame[1] < -0.02F, "240fps frame 1 must immediately accelerate strafe < 0");
        assertTrue(first240Frame[2] > 0.02F, "240fps frame 1 must immediately accelerate vertical > 0");

        // Frame-rate independence: 1x 50ms (20Hz) vs 3x 16.67ms (60Hz) vs 6x 8.33ms (120Hz) vs 12x 4.17ms (240Hz)
        float v20 = CameraOrbitService.stepSmoothAxes(0.0F, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.05F)[0];
        float v60 = 0.0F;
        for (int i = 0; i < 3; i++) {
            v60 = CameraOrbitService.stepSmoothAxes(v60, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.05F / 3.0F)[0];
        }
        float v120 = 0.0F;
        for (int i = 0; i < 6; i++) {
            v120 = CameraOrbitService.stepSmoothAxes(v120, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.05F / 6.0F)[0];
        }
        float v240 = 0.0F;
        for (int i = 0; i < 12; i++) {
            v240 = CameraOrbitService.stepSmoothAxes(v240, 0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.05F / 12.0F)[0];
        }
        assertEquals(v20, v60, 1.0E-4F);
        assertEquals(v20, v120, 1.0E-4F);
        assertEquals(v20, v240, 1.0E-4F);

        // Source-level regression guards for lifecycle, NEI Esc, scroll router, duplicate ghost removal & anchor sync
        String builderScreenSrc = readUtf8(
                "src/main/java/com/rtsbuilding/rtsbuilding/client/screen/standalone/BuilderScreen.java");
        assertTrue(builderScreenSrc.contains("NeiBridge.isAnyTextFieldFocused()"));
        assertTrue(builderScreenSrc.contains("NeiBridge.clearNeiTextFocus()"));
        assertTrue(builderScreenSrc.contains("normalizeWheelScrollNotches(wheel)"));
        assertFalse(builderScreenSrc.contains("wheel / 120.0D"),
                "Must never divide raw lwjgl3ify ±1 wheel deltas by 120.0D into 0.0083!");

        String scrollRouterSrc = readUtf8(
                "src/main/java/com/rtsbuilding/rtsbuilding/client/screen/standalone/BuilderScreenScrollRouter.java");
        assertFalse(scrollRouterSrc.contains("getBuilder3dHud().handleMouseWheel("),
                "BuilderScreenScrollRouter must route through mouseScrolled(mouseX, mouseY, scrollY) so drawers/NEI aren't hijacked");

        String shapeCtrlSrc = readUtf8(
                "src/main/java/com/rtsbuilding/rtsbuilding/client/screen/handler/ScreenShapeController.java");
        assertFalse(shapeCtrlSrc.contains("PlacementAnimationRenderer.addPendingBatch("),
                "ScreenShapeController.placeWithShape must not add duplicate 5-second pending ghost batch");
        assertTrue(shapeCtrlSrc.contains("onScreenRemoved()"));

        String lifecycleSrc = readUtf8(
                "src/main/java/com/rtsbuilding/rtsbuilding/client/screen/standalone/BuilderScreenLifecycleOwner.java");
        assertTrue(lifecycleSrc.contains("PlacementHistoryManager.get().clear()"));

        String inputGateSrc = readUtf8(
                "src/main/java/com/rtsbuilding/rtsbuilding/client/input/RtsClientInputGate.java");
        assertTrue(inputGateSrc.contains("ClientRtsController.get().clearState()"));
        assertTrue(inputGateSrc.contains("PlacementAnimationRenderer.clearAll()"));

        String camOrbitSrc = readUtf8(
                "src/main/java/com/rtsbuilding/rtsbuilding/client/service/CameraOrbitService.java");
        assertTrue(camOrbitSrc.contains("syncLocalAnchor("));
        assertTrue(camOrbitSrc.contains("input.forward(), frameSeconds"));

        String taskMgrSrc = readUtf8("src/main/java/com/gtnhrts/execution/TaskManager.java");
        assertTrue(taskMgrSrc.contains("ProjectionManager.get().resetForWorldUnload()"));
        assertTrue(taskMgrSrc.contains("DemolitionManager.get().resetForWorldUnload()"));
        assertTrue(taskMgrSrc.contains("ClientRtsController.get().clearState()"));
    }

    private static String readUtf8(String relPath) throws Exception {
        return new String(Files.readAllBytes(Paths.get(relPath)), StandardCharsets.UTF_8);
    }
}
