package com.gtnhrts;

import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.building.projection.DemolitionManager;
import com.gtnhrts.building.projection.GhostProjection;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.building.topdown.client.service.CameraOrbitService;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.ui.screen.Builder3DHud;
import com.gtnhrts.world.BlockPos3;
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
 * 第 2 轮切片 5 纯 Java 无头 JUnit 5 验证测试套件：
 * 3D 建造器 HUD 交互体验、跨管理器的 {@code Ctrl+Z} 撤销序列与 {@code clearAll()} 误清空恢复、
 * 跨维度坐标隔离（主世界 {@code 0} / 下界 {@code -1} / 个人维度 {@code 180}）、{@link AreaBoxSelection} 右键取消
 * 与多刻度/{@code Alt+滚轮} 高度调节数学逻辑、清空二次确认保护，以及每帧平滑相机插值运动。
 *
 * <p>严格零 Minecraft 或 LWJGL 类导入依赖。</p>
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

        // 清空本就为空的队列绝不能压入幽灵撤销记录
        dm.clearAll();
        assertEquals(0, dm.getUndoCount());
        assertFalse(dm.undoLastAction());

        // 第 1 步：先添加单个目标，再批量添加 2 个目标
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

        // 第 2 步：误触 clearAll() 时将全部 3 个目标快照保存为一条 RESTORE 恢复记录！
        dm.clearAll();
        assertEquals(0, dm.size(), "clearAll() must empty active demolition targets");
        assertEquals(3, dm.getUndoCount(), "clearAll() on non-empty queue must push RESTORE undo action");

        // 第 3 步：按下 Ctrl+Z（undoLastAction）一次性完整恢复刚才清空的 3 个目标！
        assertTrue(dm.undoLastAction(), "undoLastAction must recover clearAll() via UndoKind.RESTORE");
        assertEquals(3, dm.size());
        assertNotNull(dm.getTarget(0, p1));
        assertNotNull(dm.getTarget(0, p2));
        assertNotNull(dm.getTarget(0, p3));

        // 第 4 步：再次撤销（通过 undoLastAdd 别名）弹出刚才批量添加的 2 个方块，仅保留 p1
        assertTrue(dm.undoLastAdd());
        assertEquals(1, dm.size());
        assertNotNull(dm.getTarget(0, p1));
        assertNull(dm.getTarget(0, p2));
        assertNull(dm.getTarget(0, p3));

        // 第 5 步：继续撤销弹出最初添加的单个方块，队列彻底归空
        assertTrue(dm.undoLastAction());
        assertEquals(0, dm.size());
        assertEquals(0, dm.getUndoCount());
        assertEquals(0L, dm.getLastUndoableSeq());

        // 第 6 步：卸载世界时调用 resetForWorldUnload 彻底清空目标队列与撤销历史栈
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

        // 交错执行操作：投影 #1 -> 拆除 #2 -> 拆除 #3 -> 投影 #4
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

        // 当前选中拆除工具或打开拆除抽屉时，即便投影序号 s4 > s3 也强制优先撤销拆除操作
        assertTrue(Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst("DEMOLISH", null, s4, s3));
        assertTrue(Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst("SINGLE", "demo", s4, s3));
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.DEMOLITION,
                Builder3DHud.UndoRoutingPolicy.selectTarget("DEMOLISH", null, pm.getUndoCount(), s4, dm.getUndoCount(), s3));

        // 在中性模式下（Tool=SINGLE，Drawer=null），Ctrl+Z 严格按全局时间逆序回退：
        // 第 1 次 Ctrl+Z：s4 > s3 -> 撤销投影 #4 (gp2)
        boolean pref1 = Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst(
                "SINGLE", null, pm.getLastUndoableSeq(), dm.getLastUndoableSeq());
        assertFalse(pref1);
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.PROJECTION,
                Builder3DHud.UndoRoutingPolicy.executeWithFallback(pref1, pm::undoLastAction, dm::undoLastAction));
        assertEquals(1, pm.size());
        assertEquals(s1, pm.getLastUndoableSeq(), "Projection top sequence must reveal gp1's s1 after popping gp2");

        // 第 2 次 Ctrl+Z：此时拆除栈顶 dm (s3) > 投影栈顶 pm (s1) -> 撤销拆除 #3！
        boolean pref2 = Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst(
                "SINGLE", null, pm.getLastUndoableSeq(), dm.getLastUndoableSeq());
        assertTrue(pref2);
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.DEMOLITION,
                Builder3DHud.UndoRoutingPolicy.executeWithFallback(pref2, pm::undoLastAction, dm::undoLastAction));
        assertEquals(1, dm.size());
        assertEquals(s2, dm.getLastUndoableSeq(), "Demolition top sequence must reveal s2 after popping s3");

        // 第 3 次 Ctrl+Z：dm (s2) > pm (s1) -> 撤销拆除 #2！
        boolean pref3 = Builder3DHud.UndoRoutingPolicy.preferDemolitionFirst(
                "SINGLE", null, pm.getLastUndoableSeq(), dm.getLastUndoableSeq());
        assertTrue(pref3);
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.DEMOLITION,
                Builder3DHud.UndoRoutingPolicy.executeWithFallback(pref3, pm::undoLastAction, dm::undoLastAction));
        assertEquals(0, dm.size());
        assertEquals(0L, dm.getLastUndoableSeq());

        // 即便当前手持拆除工具，当拆除撤销栈已空时，Ctrl+Z 也会自动回退去撤销投影 #1！
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.PROJECTION,
                Builder3DHud.UndoRoutingPolicy.selectTarget(
                        "DEMOLISH", "demo", pm.getUndoCount(), pm.getLastUndoableSeq(), dm.getUndoCount(), dm.getLastUndoableSeq()));
        assertEquals(Builder3DHud.UndoRoutingPolicy.UndoDomain.PROJECTION,
                Builder3DHud.UndoRoutingPolicy.executeWithFallback(true, pm::undoLastAction, dm::undoLastAction));
        assertEquals(0, pm.size());

        // 两个撤销栈均为空 -> 返回 NONE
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

        // 旧版无维度参数构造器默认归属主世界（维度 0）
        DemolitionManager.DemolitionTarget legacyDt = new DemolitionManager.DemolitionTarget(sharedPos, "Legacy");
        assertEquals(0, legacyDt.dimensionId);
        GhostProjection legacyGp = new GhostProjection(sharedPos, overworldBrick, null, null, "Legacy");
        assertEquals(0, legacyGp.dimensionId);
        assertEquals(-1, legacyGp.withDimension(-1).dimensionId);

        // 在主世界 (0)、下界 (-1) 与个人维度 (180) 的完全相同坐标 (24, 70, -16) 处分别放置虚影投影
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

        // 在主世界 (0) 与下界 (-1) 的完全相同坐标 (24, 70, -16) 处分别排入待拆除目标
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

        // 移除下界的拆除目标后，主世界相同 (x,y,z) 坐标处的拆除目标必须 100% 完好保留！
        dm.removeTarget(-1, sharedPos);
        assertNull(dm.getTarget(-1, sharedPos));
        assertSame(owDem, dm.getTarget(0, sharedPos));
    }

    @Test
    void areaBoxSelectionSupportsRightClickCancelMultiNotchAndAltWheelFourBlockSteps() {
        // 纯步进数学验证：保留多刻度连滚增量与按住 Alt 时的 ±4 倍速乘数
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

        // 已定下第 1 个角点 -> 右键点击立即取消回到 IDLE 状态；左键点击（button 0）绝不误触发取消
        box.setCornerA(10, 64, 10);
        assertTrue(box.hasCornerA());
        assertFalse(box.cancelOnRightClick(0), "Left-click must NOT cancel active selection");
        assertTrue(box.hasCornerA());
        assertTrue(box.cancelOnRightClick(1), "Right-click must cancel CORNER_A_SET back to IDLE");
        assertTrue(box.isIdle());

        // 选区框就绪后 -> 先用 Alt+滚轮调整顶底高度，再右键点击取消整个选区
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
        // 1. 清空二次确认策略：数量 <= 10 或按住 Shift 时立即清空；数量 > 10 且未按 Shift 时需在 3000ms 内二次点击确认
        Builder3DHud.ClearAllConfirmPolicy guard = new Builder3DHud.ClearAllConfirmPolicy();
        assertEquals("再点一次确认清空 (或按住Shift点击)", Builder3DHud.ClearAllConfirmPolicy.CONFIRM_PROMPT);

        assertTrue(guard.onClick(0, false, 1000L));
        assertTrue(guard.onClick(10, false, 1000L), "Queue of 10 clears immediately in 1 click");
        assertTrue(guard.onClick(25, true, 1000L), "Shift+Click bypasses confirmation even for >10 items");
        assertFalse(guard.isArmed(1000L));

        // t=1000ms 时未按 Shift 点击清空 11 项 -> 进入待确认预备状态，有效期至 t=4000ms
        assertFalse(guard.onClick(11, false, 1000L), "First click on 11 items without Shift must arm, not clear");
        assertTrue(guard.isArmed(1000L));
        assertTrue(guard.isArmed(4000L));
        assertFalse(guard.isArmed(4001L), "Confirmation window must expire after 3000ms");

        // 超时后（t=4500ms）再次点击不会直接清空，而是重新进入预备确认状态！
        assertFalse(guard.onClick(11, false, 4500L));
        assertTrue(guard.isArmed(6000L));

        // 在 3000ms 有效期内（t=6000ms）完成二次点击，确认执行清空并解除预备状态！
        assertTrue(guard.onClick(11, false, 6000L));
        assertFalse(guard.isArmed(6000L));

        // 2. 滚轮事件路由优先级：框选器 areaBox 绝不能抢夺模态弹窗、抽屉/气泡框、HUD 边框或 NEI 的滚轮事件！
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

        // 3. 快捷栏右键清空槽位与拆除模式下右键取消单格标记的判定谓词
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
        // 240fps 高刷首帧（1/240 秒）在第 1 帧立即产生平滑位移响应，而非卡在 0 等下一个 20Hz 游戏刻！
        float[] first240Frame = CameraOrbitService.stepSmoothAxes(0.0F, 0.0F, 0.0F, 1.0F, -1.0F, 1.0F, 1.0F / 240.0F);
        assertTrue(first240Frame[0] > 0.02F, "240fps frame 1 must immediately accelerate forward > 0");
        assertTrue(first240Frame[1] < -0.02F, "240fps frame 1 must immediately accelerate strafe < 0");
        assertTrue(first240Frame[2] > 0.02F, "240fps frame 1 must immediately accelerate vertical > 0");

        // 帧率无关性验证：对比 1x 50ms (20Hz)、3x 16.67ms (60Hz)、6x 8.33ms (120Hz) 与 12x 4.17ms (240Hz)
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

        // 针对生命周期清理、NEI Esc 键关闭、滚轮路由、重复虚影剔除与锚点同步的源码级回归守卫
        String builderScreenSrc = readUtf8(
                "src/main/java/com/gtnhrts/building/topdown/client/screen/standalone/BuilderScreen.java");
        assertTrue(builderScreenSrc.contains("NeiBridge.isAnyTextFieldFocused()"));
        assertTrue(builderScreenSrc.contains("NeiBridge.clearNeiTextFocus()"));
        assertTrue(builderScreenSrc.contains("normalizeWheelScrollNotches(wheel)"));
        assertFalse(builderScreenSrc.contains("wheel / 120.0D"),
                "Must never divide raw lwjgl3ify ±1 wheel deltas by 120.0D into 0.0083!");

        String scrollRouterSrc = readUtf8(
                "src/main/java/com/gtnhrts/building/topdown/client/screen/standalone/BuilderScreenScrollRouter.java");
        assertFalse(scrollRouterSrc.contains("getBuilder3dHud().handleMouseWheel("),
                "BuilderScreenScrollRouter must route through mouseScrolled(mouseX, mouseY, scrollY) so drawers/NEI aren't hijacked");

        String shapeCtrlSrc = readUtf8(
                "src/main/java/com/gtnhrts/building/topdown/client/screen/handler/ScreenShapeController.java");
        assertFalse(shapeCtrlSrc.contains("PlacementAnimationRenderer.addPendingBatch("),
                "ScreenShapeController.placeWithShape must not add duplicate 5-second pending ghost batch");
        assertTrue(shapeCtrlSrc.contains("onScreenRemoved()"));

        String lifecycleSrc = readUtf8(
                "src/main/java/com/gtnhrts/building/topdown/client/screen/standalone/BuilderScreenLifecycleOwner.java");
        assertTrue(lifecycleSrc.contains("PlacementHistoryManager.get().clear()"));

        String inputGateSrc = readUtf8(
                "src/main/java/com/gtnhrts/building/topdown/client/input/RtsClientInputGate.java");
        assertTrue(inputGateSrc.contains("ClientRtsController.get().clearState()"));
        assertTrue(inputGateSrc.contains("PlacementAnimationRenderer.clearAll()"));

        String camOrbitSrc = readUtf8(
                "src/main/java/com/gtnhrts/building/topdown/client/service/CameraOrbitService.java");
        assertTrue(camOrbitSrc.contains("syncLocalAnchor("));
        assertTrue(camOrbitSrc.contains("input.forward(), frameSeconds"));

        String taskMgrSrc = readUtf8("src/main/java/com/gtnhrts/production/execution/TaskManager.java");
        assertTrue(taskMgrSrc.contains("ProjectionManager.get().resetForWorldUnload()"));
        assertTrue(taskMgrSrc.contains("DemolitionManager.get().resetForWorldUnload()"));
        assertTrue(taskMgrSrc.contains("ClientRtsController.get().clearState()"));
    }

    private static String readUtf8(String relPath) throws Exception {
        return new String(Files.readAllBytes(Paths.get(relPath)), StandardCharsets.UTF_8);
    }
}
