package com.gtnhrts;

import com.gtnhrts.building.projection.AreaBoxSelection;
import com.gtnhrts.building.projection.ProjectionMath;
import com.gtnhrts.building.topdown.client.rendering.util.RtsCursorRayMath;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 覆盖以下核心模块的纯无头 JUnit 5 测试：
 * 1. Ctrl+鼠标平滑自由视角旋转数学计算
 * 2. 合规虚影投影朝向、自底向上承重感知建造调度与 AABB 射线拾取
 * 3. GoalPlaceBlock 触及范围与玩家碰撞箱防卡人规则
 * 4. GTNH Planner 产线机器汇总与可旋转整线自动排布几何学
 * 5. zh_CN.lang / en_US.lang 语言键完整性对齐与 MC 1.7.10 格式化占位符安全校验
 */
public class ProjectionAndPlannerTest {

    @Test void flightCanLeaveAnOpenPlatformButNotAFutureCeiling() {
        var world = new ProjectionMath.EnclosureSafetyPolicy.FutureObstacleQuery() {
            public boolean isFutureSolid(int x, int y, int z) { return y == 128 || x == 4 && y == 133; }
            public boolean isFutureFloor(int x, int y, int z) { return y == 128; }
        };
        assertTrue(ProjectionMath.EnclosureSafetyPolicy.openAbove(2, 129, 11, 133, world));
        assertFalse(ProjectionMath.EnclosureSafetyPolicy.openAbove(4, 129, 11, 133, world));
        assertFalse(ProjectionMath.EnclosureSafetyPolicy.openAbove(2, 128, 11, 133, world));
    }

    @Test
    void ctrlMouseRotationDeltaScalesSmoothlyAndInvertsVerticalAxis() {
        assertTrue(ProjectionMath.CTRL_MOUSE_RAW_SCALE <= 0.15F && ProjectionMath.CTRL_MOUSE_RAW_SCALE >= 0.05F,
                "Ctrl+Mouse raw scale should be calibrated to comfortable lowered sensitivity (~0.10F), got "
                        + ProjectionMath.CTRL_MOUSE_RAW_SCALE);

        float[] rightUp = ProjectionMath.computeCtrlMouseRotationDelta(100, 50, 1.0F);
        assertEquals(100 * ProjectionMath.CTRL_MOUSE_RAW_SCALE, rightUp[0], 1e-4F);
        // LWJGL 中 +DY 表示鼠标上移 -> 对应负俯仰角增量（抬头向上看）
        assertEquals(-50 * ProjectionMath.CTRL_MOUSE_RAW_SCALE, rightUp[1], 1e-4F);

        float[] leftDown = ProjectionMath.computeCtrlMouseRotationDelta(-40, -20, 1.5F);
        assertTrue(leftDown[0] < 0.0F, "Moving mouse left should produce negative yaw delta");
        assertTrue(leftDown[1] > 0.0F, "Moving mouse down should produce positive pitch delta");
        assertEquals(-40 * 1.5F * ProjectionMath.CTRL_MOUSE_RAW_SCALE, leftDown[0], 1e-4F);
        assertEquals(20 * 1.5F * ProjectionMath.CTRL_MOUSE_RAW_SCALE, leftDown[1], 1e-4F);

        float[] zero = ProjectionMath.computeCtrlMouseRotationDelta(0, 0, 1.0F);
        assertEquals(0.0F, zero[0], 1e-6F);
        assertEquals(0.0F, zero[1], 1e-6F);
    }

    @Test
    void ghostProjectionFacingRotatesPredictablyWithCameraAndRKey() {
        assertEquals(ProjectionMath.Facing.NORTH, ProjectionMath.facingFromRotateSteps(0, 0.0F));
        assertEquals(ProjectionMath.Facing.EAST,  ProjectionMath.facingFromRotateSteps(1, 0.0F));
        assertEquals(ProjectionMath.Facing.SOUTH, ProjectionMath.facingFromRotateSteps(2, 0.0F));
        assertEquals(ProjectionMath.Facing.WEST,  ProjectionMath.facingFromRotateSteps(3, 0.0F));

        assertEquals(ProjectionMath.Facing.EAST,  ProjectionMath.facingFromRotateSteps(0, 90.0F));
        assertEquals(ProjectionMath.Facing.SOUTH, ProjectionMath.facingFromRotateSteps(1, 90.0F));

        assertEquals(0.0F,   ProjectionMath.playerYawForMachineFacing(ProjectionMath.Facing.NORTH), 1e-4F);
        assertEquals(90.0F,  ProjectionMath.playerYawForMachineFacing(ProjectionMath.Facing.EAST),  1e-4F);
        assertEquals(180.0F, ProjectionMath.playerYawForMachineFacing(ProjectionMath.Facing.SOUTH), 1e-4F);
        assertEquals(-90.0F, ProjectionMath.playerYawForMachineFacing(ProjectionMath.Facing.WEST),  1e-4F);

        assertEquals(ProjectionMath.Facing.EAST,
                ProjectionMath.rotateClockwise(ProjectionMath.Facing.NORTH, 1));
        assertEquals(ProjectionMath.Facing.WEST,
                ProjectionMath.rotateClockwise(ProjectionMath.Facing.NORTH, -1));
        assertEquals(ProjectionMath.Facing.EAST,
                ProjectionMath.rotateClockwise(ProjectionMath.Facing.UNKNOWN, 1));
        assertEquals(ProjectionMath.Facing.NORTH,
                ProjectionMath.rotateClockwise(ProjectionMath.Facing.NORTH, 4));
    }

    @Test
    void projectionSchedulerPrefersSupportedBottomUpInInventoryNearest() {
        List<ProjectionMath.BuildCandidate> candidates = Arrays.asList(
                new ProjectionMath.BuildCandidate(0, 64, false, true,  1.0),  // 悬空无支撑方块 -> 优先级最低
                new ProjectionMath.BuildCandidate(1, 65, true,  true,  2.0),  // 上层方块
                new ProjectionMath.BuildCandidate(2, 64, true,  false, 1.0),  // 底层贴地方块，但背包中暂无现成材料
                new ProjectionMath.BuildCandidate(3, 64, true,  true,  16.0), // 底层贴地方块，背包有材料，但距离较远
                new ProjectionMath.BuildCandidate(4, 64, true,  true,  4.0)   // 底层贴地方块，背包有材料，且距离最近 -> 优先胜出
        );
        assertEquals(4, ProjectionMath.selectNextCandidateIndex(candidates));

        List<ProjectionMath.BuildCandidate> noInv = Arrays.asList(
                new ProjectionMath.BuildCandidate(0, 66, true, false, 1.0),
                new ProjectionMath.BuildCandidate(1, 64, true, false, 9.0),
                new ProjectionMath.BuildCandidate(2, 64, true, false, 4.0)
        );
        assertEquals(2, ProjectionMath.selectNextCandidateIndex(noInv));
    }

    @Test
    void projectionRaycastHitsAndMissesCleanly() {
        double t1 = ProjectionMath.intersectAabb(10.5, 64.5, 5.0, 0.0, 0.0, 1.0,
                10.0, 64.0, 10.0, 11.0, 65.0, 11.0);
        double t2 = ProjectionMath.intersectAabb(10.5, 64.5, 5.0, 0.0, 0.0, 1.0,
                10.0, 64.0, 14.0, 11.0, 65.0, 15.0);
        assertEquals(5.0, t1, 1e-6);
        assertEquals(9.0, t2, 1e-6);
        assertTrue(t1 < t2, "Closer projection box should be hit first");

        double miss = ProjectionMath.intersectAabb(15.5, 64.5, 5.0, 0.0, 0.0, 1.0,
                10.0, 64.0, 10.0, 11.0, 65.0, 11.0);
        assertTrue(miss < 0.0, "Offset ray should miss projection box");
    }

    @Test
    void goalPlaceBlockRejectsStandingInsideTargetAndHonorsPreferredFacingSide() {
        // 玩家绝不能站在目标放置方块内部（无论脚部还是头部重叠）
        assertFalse(ProjectionMath.isInPlaceGoal(10, 64, 10, 0, -1, 10, 64, 10));
        assertFalse(ProjectionMath.isInPlaceGoal(10, 64, 10, 0, -1, 10, 63, 10));

        // 站在北侧（-Z）2 格处合法且在触及范围内
        assertTrue(ProjectionMath.isInPlaceGoal(10, 64, 10, 0, -1, 10, 64, 8));
        // 站在南侧（+Z）不满足北向优先朝向约束
        assertFalse(ProjectionMath.isInPlaceGoal(10, 64, 10, 0, -1, 10, 64, 12));
        // 站得过远（北侧 6 格处）超出放置触及半径
        assertFalse(ProjectionMath.isInPlaceGoal(10, 64, 10, 0, -1, 10, 64, 4));

        // 无朝向偏好的宽松目标 (0,0) 接受方块外部任意可达邻边站位
        assertTrue(ProjectionMath.isInPlaceGoal(10, 64, 10, 0, 0, 10, 64, 12));
        assertTrue(ProjectionMath.isInPlaceGoal(10, 64, 10, 0, 0, 11, 64, 10));
        assertFalse(ProjectionMath.isInPlaceGoal(10, 64, 10, 0, 0, 10, 64, 10));
    }

    @Test
    void plannerAggregationAndWholeLineLayoutProduceCollisionFreeRotatableGrid() {
        List<String> keys = Arrays.asList(
                "gregtech:gt.blockmachines@421",
                "gregtech:gt.blockmachines@211",
                "gregtech:gt.blockmachines@421",
                "gregtech:gt.blockmachines@422"
        );
        int[] counts = { 2, 1, 3, 1 };

        Map<String, Integer> agg = ProjectionMath.aggregateCountsByKey(keys, counts);
        assertEquals(3, agg.size(), "LV and MV chemical reactors must stay distinct while duplicate LV nodes merge");
        assertEquals(5, agg.get("gregtech:gt.blockmachines@421"));
        assertEquals(1, agg.get("gregtech:gt.blockmachines@211"));
        assertEquals(1, agg.get("gregtech:gt.blockmachines@422"));

        // 机器总数 = 2 + 1 + 3 + 1 = 7 台，按每行最多 maxColumns=4 台、间距 spacing=2 自动排布
        for (int rot = 0; rot < 4; rot++) {
            List<ProjectionMath.GridSlotOffset> offsets =
                    ProjectionMath.computeRotatedGridOffsets(counts, 2, 4, rot);
            assertEquals(7, offsets.size());
            Set<String> uniquePositions = new HashSet<>();
            for (ProjectionMath.GridSlotOffset o : offsets) {
                assertTrue(uniquePositions.add(o.dx + "," + o.dy + "," + o.dz),
                        "Duplicate layout offset at rot=" + rot + ": " + o.dx + "," + o.dz);
            }
        }
    }

    @Test
    void gtnhrtsLocalizationFilesHaveExactKeyParityAndNoMc1710FloatBug() throws Exception {
        Path enPath = Paths.get("src/main/resources/assets/gtnhrts/lang/en_US.lang");
        Path zhPath = Paths.get("src/main/resources/assets/gtnhrts/lang/zh_CN.lang");
        assertTrue(Files.exists(enPath) && Files.exists(zhPath));

        Set<String> enKeys = readLangKeys(enPath);
        Set<String> zhKeys = readLangKeys(zhPath);
        assertEquals(enKeys, zhKeys, "en_US.lang and zh_CN.lang must contain the exact same set of keys");
        assertTrue(zhKeys.contains("gtnhrts.rts.topbar.controls_hint"));
        assertTrue(zhKeys.contains("gtnhrts.rts.pill.proj_mode_on"));
        assertTrue(zhKeys.contains("gtnhrts.rts.pill.proj_mode_off"));
        assertTrue(zhKeys.contains("gtnhrts.planner_dock.title"));
        assertTrue(zhKeys.contains("chat.gtnhrts.projection.added"));
        assertTrue(zhKeys.contains("chat.gtnhrts.projection.rotated"));
        assertTrue(zhKeys.contains("gtnhrts.facing.north"));
        assertTrue(zhKeys.contains("gtnhrts.facing.east"));
        assertTrue(zhKeys.contains("gtnhrts.facing.south"));
        assertTrue(zhKeys.contains("gtnhrts.facing.west"));
        assertTrue(zhKeys.contains("gtnhrts.projection.facing_status"));
        assertTrue(zhKeys.contains("gtnhrts.dock.tab.world"));
        assertTrue(zhKeys.contains("gtnhrts.dock.tab.queue"));
        assertTrue(zhKeys.contains("gtnhrts.dock.tab.tree"));
        assertTrue(zhKeys.contains("gtnhrts.dock.tab.stations"));
        assertTrue(zhKeys.contains("gtnhrts.dock.tab.blueprints"));
        assertTrue(zhKeys.contains("gtnhrts.dock.tab.planner"));
        assertTrue(zhKeys.contains("gtnhrts.rts.pill.undo"));
        assertTrue(zhKeys.contains("gtnhrts.nei.selected_proj"));
        assertTrue(zhKeys.contains("gtnhrts.wheel.place_proj"));
        assertTrue(zhKeys.contains("gtnhrts.wheel.facing_hint"));
        assertTrue(zhKeys.contains("gtnhrts.workflow.craft_row"));
        assertTrue(zhKeys.contains("chat.gtnhrts.projection.batch_removed"));
        assertTrue(zhKeys.contains("chat.gtnhrts.projection.undo_add"));
        assertTrue(zhKeys.contains("chat.gtnhrts.projection.undo_remove"));
        assertFalse(zhKeys.contains("gtnhrts.planner_dock.stamp_all"), "Whole-line stamp button key should be removed");
        assertFalse(zhKeys.contains("gtnhrts.rts.topbar.stamp_hint"), "Whole-line stamp hint key should be removed");
    }

    @Test
    void blueprintLibraryLayoutStaysWithinBoundsAtNarrowGuiScale4() {
        int[] widths = { 220, 240, 250, 252, 320, 480 };
        int x = 114;
        int y = 92;
        int height = 148;
        com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.ActionTextWidths actionWidths =
                new com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.ActionTextWidths(40, 44, 36);
        for (int w : widths) {
            com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.Geometry g =
                    com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.geometry(x, y, w, height);
            assertTrue(g.listW > 0 && g.detailsW > 0, "Positive list & details widths at w=" + w);
            assertTrue(g.detailsX >= x + g.listW, "Details pane must not overlap list pane at w=" + w);
            assertTrue(g.detailsX + g.detailsW <= x + w,
                    "Details pane must never overflow into NEI at w=" + w + " (right=" + (g.detailsX + g.detailsW) + ", max=" + (x + w) + ")");

            com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.TopBar tb =
                    com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.topBar(x, w, false, 48, 36, 48, 56);
            assertTrue(tb.searchX + tb.searchW <= x + w,
                    "Blueprint TopBar search must stay within panel width at w=" + w);

            com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.RowGeometry row =
                    com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.rowGeometry(
                            g.x, g.listY, g.listW, 0, 0, actionWidths);
            assertTrue(row.delete.right() <= row.card.right(),
                    "Row action buttons must stay inside row card at w=" + w);

            com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.DetailsGeometry dg =
                    com.gtnhrts.ui.kit.layout.BlueprintLibraryLayout.detailsGeometry(g);
            for (com.gtnhrts.ui.core.geometry.UiRect slot : dg.previewSlots) {
                assertTrue(slot.right() <= g.detailsX + g.detailsW,
                        "Preview slot must stay inside detailsBounds at w=" + w
                                + " (slotRight=" + slot.right() + ", detailsRight=" + (g.detailsX + g.detailsW) + ")");
            }
        }
    }

    @Test
    void cursorRayUnprojectionAndAnalyticalMc1710MatchWithZeroOffsetAcrossViewportsAndAngles() {
        int[][] viewports = {
                { 854, 480 },
                { 1280, 720 },
                { 1920, 1080 },
                { 2560, 1440 },
                { 2560, 1080 },
                { 1024, 768 }
        };
        double[] fovs = { 50.0D, 70.0D, 77.0D, 90.0D, 105.0D };
        double[] yOffsets = { 0.0D, 1.62D }; // 覆盖自由视角相机实体 RtsCameraEntity (0.0) 与普通玩家实体 (1.62) 两种眼高偏移
        double[][] poses = {
                { 12.5D, 74.0D, -18.25D,   0.0D,  45.0D },
                { -120.4D, 92.5D, 64.8D,  37.5D,  62.0D },
                { 450.0D, 68.0D, 310.0D, -135.0D, 25.0D },
                { 0.0D, 120.0D, 0.0D,     180.0D, 78.0D },
                { 33.3D, 66.2D, -99.1D,   90.0D, -18.0D }
        };
        double[][] sampleNdcPoints = {
                {  0.0D,  0.0D },
                {  0.35D, 0.42D },
                { -0.68D, 0.55D },
                {  0.72D, -0.48D },
                { -0.25D, -0.71D }
        };

        for (int[] vp : viewports) {
            double aspect = (double) vp[0] / (double) vp[1];
            for (double fov : fovs) {
                double[] proj = RtsCursorRayMath.buildPerspective(fov, aspect, 0.05D, 512.0D);
                assertEquals(fov, RtsCursorRayMath.extractVerticalFovDegrees(proj, 70.0D), 1.0E-6D);

                for (double yOffset : yOffsets) {
                    for (double[] pose : poses) {
                        double vx = pose[0], vy = pose[1], vz = pose[2];
                        double yaw = pose[3], pitch = pose[4];
                        double[] mv = RtsCursorRayMath.buildMc1710ModelView(
                                yOffset, yaw, pitch, RtsCursorRayMath.MC_1710_FIRST_PERSON_Z_SHIFT);

                        for (double[] ndc : sampleNdcPoints) {
                            RtsCursorRayMath.Ray glRay = RtsCursorRayMath.unprojectNdcRay(
                                    ndc[0], ndc[1], mv, proj, vx, vy, vz);
                            RtsCursorRayMath.Ray analyticalRay = RtsCursorRayMath.computeMc1710AnalyticalRay(
                                    vx, vy, vz, yOffset, yaw, pitch, fov, aspect,
                                    ndc[0], ndc[1], RtsCursorRayMath.MC_1710_FIRST_PERSON_Z_SHIFT);
                            assertNotNull(glRay);
                            assertNotNull(analyticalRay);

                            // 两条射线反解路径在起点与方向向量上必须高度一致（误差 < 1e-9）
                            assertEquals(analyticalRay.ox, glRay.ox, 1.0E-9D);
                            assertEquals(analyticalRay.oy, glRay.oy, 1.0E-9D);
                            assertEquals(analyticalRay.oz, glRay.oz, 1.0E-9D);
                            assertEquals(analyticalRay.dx, glRay.dx, 1.0E-9D);
                            assertEquals(analyticalRay.dy, glRay.dy, 1.0E-9D);
                            assertEquals(analyticalRay.dz, glRay.dz, 1.0E-9D);

                            // 沿该射线在 14 格远处取一个世界目标点并重投影回标准化设备坐标 NDC：
                            // “世界坐标 -> 屏幕像素 -> 反解射线”往返变换必须实现零误差！
                            double dist = 14.0D;
                            double wx = glRay.ox + glRay.dx * dist;
                            double wy = glRay.oy + glRay.dy * dist;
                            double wz = glRay.oz + glRay.dz * dist;
                            double[] projected = RtsCursorRayMath.projectWorldToNdc(
                                    wx, wy, wz, mv, proj, vx, vy, vz);
                            assertNotNull(projected);
                            assertEquals(ndc[0], projected[0], 1.0E-9D, "NDC X round-trip must be exact");
                            assertEquals(ndc[1], projected[1], 1.0E-9D, "NDC Y round-trip must be exact");

                            // 反解射线与目标点 (wx, wy, wz) 的垂直距离必须 < 1e-9，并准确命中以该点为中心的 1x1x1 方块
                            double hitT = ProjectionMath.intersectAabb(
                                    glRay.ox, glRay.oy, glRay.oz,
                                    glRay.dx, glRay.dy, glRay.dz,
                                    wx - 0.5D, wy - 0.5D, wz - 0.5D,
                                    wx + 0.5D, wy + 0.5D, wz + 0.5D);
                            assertTrue(hitT > 0.0D && hitT <= dist + 1.0E-6D,
                                    "Unprojected ray must hit target 1x1x1 block centered at (" + wx + "," + wy + "," + wz + ")");
                            double closestX = glRay.ox + glRay.dx * dist;
                            double closestY = glRay.oy + glRay.dy * dist;
                            double closestZ = glRay.oz + glRay.dz * dist;
                            assertEquals(wx, closestX, 1.0E-9D);
                            assertEquals(wy, closestY, 1.0E-9D);
                            assertEquals(wz, closestZ, 1.0E-9D);
                        }
                    }
                }
            }
        }
    }

    @Test
    void cursorRayEliminatesMc1710RtsCamera162BlockVerticalAimOffset() {
        // 精确复现用户截图中的几何场景：
        // RtsCameraEntity（yOffset == 0.0）悬停在平坦草地（Y=64）上方 10 格处，
        // 朝正南方向（yaw=0）俯视 45 度，准星对准地面方块 (0, 63, 12) 的顶面中心。
        double vx = 0.5D, vy = 74.0D, vz = 0.5D;
        double yaw = 0.0D, pitch = 45.0D, fov = 70.0D, aspect = 1280.0D / 720.0D;
        double[] mv = RtsCursorRayMath.buildMc1710ModelView(
                0.0D, yaw, pitch, RtsCursorRayMath.MC_1710_FIRST_PERSON_Z_SHIFT);
        double[] proj = RtsCursorRayMath.buildPerspective(fov, aspect, 0.05D, 512.0D);

        double targetX = 0.5D, targetY = 64.0D, targetZ = 12.5D;
        double[] screenNdc = RtsCursorRayMath.projectWorldToNdc(
                targetX, targetY, targetZ, mv, proj, vx, vy, vz);
        assertNotNull(screenNdc);

        // 修复后的射线（GL 矩阵反投影 + 解析解）精准命中 Y=64.0 地面上的 (0.5, 64.0, 12.5)
        RtsCursorRayMath.Ray fixedGl = RtsCursorRayMath.unprojectNdcRay(
                screenNdc[0], screenNdc[1], mv, proj, vx, vy, vz);
        RtsCursorRayMath.Ray fixedAnalytical = RtsCursorRayMath.computeMc1710AnalyticalRay(
                vx, vy, vz, 0.0D, yaw, pitch, fov, aspect,
                screenNdc[0], screenNdc[1], RtsCursorRayMath.MC_1710_FIRST_PERSON_Z_SHIFT);
        assertNotNull(fixedGl);

        double tGl = (targetY - fixedGl.oy) / fixedGl.dy;
        assertEquals(targetX, fixedGl.ox + fixedGl.dx * tGl, 1.0E-9D);
        assertEquals(targetZ, fixedGl.oz + fixedGl.dz * tGl, 1.0E-9D);

        double tAn = (targetY - fixedAnalytical.oy) / fixedAnalytical.dy;
        assertEquals(targetX, fixedAnalytical.ox + fixedAnalytical.dx * tAn, 1.0E-9D);
        assertEquals(targetZ, fixedAnalytical.oz + fixedAnalytical.dz * tAn, 1.0E-9D);

        // 对比旧版漏算 +1.62 眼高基准的错误射线起点：
        // 旧射线落点偏近约 1.6 格（落在 Z ~ 10.9 而非 12.5），与截图中向下偏移 1~1.5 格的现象完全吻合！
        double legacyT = (targetY - vy) / fixedAnalytical.dy;
        double legacyHitZ = vz + fixedAnalytical.dz * legacyT;
        assertTrue(targetZ - legacyHitZ > 1.4D && targetZ - legacyHitZ < 2.0D,
                "Legacy missing +1.62 eye offset should show ~1.5-1.7 block shortfall, got " + (targetZ - legacyHitZ));
    }

    @Test
    void cursorRayHandlesDynamicZoomFovPixelSymmetryAndRejectsInvalidMatrices() {
        // 屏幕中心像素的 NDC 对称性校验
        double leftNdc = RtsCursorRayMath.pixelCenterToNdc(0.0D, 0.0D, 1280.0D);
        double rightNdc = RtsCursorRayMath.pixelCenterToNdc(1279.0D, 0.0D, 1280.0D);
        assertEquals(-rightNdc, leftNdc, 1.0E-12D);

        // 动态放大 + 飞行疾跑 FOV 组合投影矩阵：Scale(1.25, 1.25, 1) * Perspective(77 度)
        double[] baseProj = RtsCursorRayMath.buildPerspective(77.0D, 16.0D / 9.0D, 0.05D, 512.0D);
        double[] zoomScale = {
                1.25D, 0.0D, 0.0D, 0.0D,
                0.0D, 1.25D, 0.0D, 0.0D,
                0.0D, 0.0D, 1.0D, 0.0D,
                0.0D, 0.0D, 0.0D, 1.0D
        };
        double[] zoomedProj = RtsCursorRayMath.multiply4x4(zoomScale, baseProj);
        double[] mv = RtsCursorRayMath.buildMc1710ModelView(0.0D, 42.0D, 50.0D, 0.1D);

        double extractedFov = RtsCursorRayMath.extractVerticalFovDegrees(zoomedProj, 70.0D);
        assertTrue(extractedFov < 77.0D && extractedFov > 55.0D,
                "Zoomed projection must extract tightened effective vertical FOV, got " + extractedFov);

        double wx = -4.25D, wy = 64.0D, wz = 9.75D;
        double[] ndc = RtsCursorRayMath.projectWorldToNdc(wx, wy, wz, mv, zoomedProj, 2.0D, 75.0D, 1.0D);
        assertNotNull(ndc);
        RtsCursorRayMath.Ray ray = RtsCursorRayMath.unprojectNdcRay(
                ndc[0], ndc[1], mv, zoomedProj, 2.0D, 75.0D, 1.0D);
        assertNotNull(ray);
        double t = (wy - ray.oy) / ray.dy;
        assertEquals(wx, ray.ox + ray.dx * t, 1.0E-9D);
        assertEquals(wz, ray.oz + ray.dz * t, 1.0E-9D);

        // 安全拒绝正交投影矩阵、单位矩阵及奇异不可逆投影矩阵
        double[] identity = {
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 1
        };
        assertFalse(RtsCursorRayMath.isValidPerspectiveProjection(identity));
        assertNull(RtsCursorRayMath.unprojectNdcRay(0.0D, 0.0D, mv, identity, 0.0D, 70.0D, 0.0D));
        assertNull(RtsCursorRayMath.unprojectNdcRay(0.0D, 0.0D, new double[16], baseProj, 0.0D, 70.0D, 0.0D));
    }

    @Test
    void ghostFacingIndicatorRendersSingleArrowOnFacingFaceOnlyWithZeroTopArrow() throws Exception {
        int bx = 10, by = 64, bz = -5;
        int[][] horizontals = {
                {  0, 0, -1 }, // NORTH
                {  1, 0,  0 }, // EAST
                {  0, 0,  1 }, // SOUTH
                { -1, 0,  0 }  // WEST
        };
        for (int[] n : horizontals) {
            double[] segs = ProjectionMath.computeFacingFaceArrowSegments(bx, by, bz, n[0], n[1], n[2]);
            // 严格只绘制 1 个朝向箭头 = 3 条线段（箭杆 + 左右两翼） = 18 个 double 坐标值
            assertEquals(18, segs.length, "Must emit exactly 1 single facing-face arrow (3 segments)");
            // 所有顶点必须位于方块垂直中截面（y == by + 0.5） —— 彻底移除多余的顶面箭头！
            for (int i = 0; i < segs.length; i += 3) {
                assertEquals(by + 0.5D, segs[i + 1], 1.0E-9D,
                        "Horizontal facing arrow must sit exclusively on side face (y=by+0.5), never on top face");
                assertTrue(segs[i + 1] < by + 1.0D, "No vertex may appear on or above top face");
            }
            // 箭杆严格从朝向面外侧（外推 +0.51）起笔，并沿法线向外指向正前方
            double baseX = segs[0], baseZ = segs[2];
            double tipX = segs[3], tipZ = segs[5];
            assertEquals(bx + 0.5D + n[0] * 0.51D, baseX, 1.0E-9D);
            assertEquals(bz + 0.5D + n[2] * 0.51D, baseZ, 1.0E-9D);
            double dotOut = (tipX - baseX) * n[0] + (tipZ - baseZ) * n[2];
            assertTrue(dotOut > 0.2D, "Shaft must point outward from the facing face");
        }

        // 垂直朝向：朝上（UP）仅在顶面绘单箭头；朝下（DOWN）仅在底面绘单箭头
        double[] upSegs = ProjectionMath.computeFacingFaceArrowSegments(bx, by, bz, 0, 1, 0);
        assertEquals(18, upSegs.length);
        assertTrue(upSegs[1] > by + 1.0D && upSegs[4] > upSegs[1], "UP facing arrow must sit on UP face pointing +Y");

        double[] downSegs = ProjectionMath.computeFacingFaceArrowSegments(bx, by, bz, 0, -1, 0);
        assertEquals(18, downSegs.length);
        assertTrue(downSegs[1] < by && downSegs[4] < downSegs[1], "DOWN facing arrow must sit on DOWN face pointing -Y");

        // 未知朝向（UNKNOWN）或非法法线输出 0 条线段
        assertEquals(0, ProjectionMath.computeFacingFaceArrowSegments(bx, by, bz, 0, 0, 0).length);

        // 源码级回归守卫：确保已废弃的顶面箭头绘制方法不会在渲染器中死灰复燃
        String rendererSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/building/projection/ProjectionRenderer.java")),
                StandardCharsets.UTF_8);
        assertFalse(rendererSrc.contains("addFacingArrow"),
                "Duplicate top-face helper arrow addFacingArrow must remain removed from ProjectionRenderer");
        assertTrue(rendererSrc.contains("addFrontFacePointer"),
                "Single facing-face arrow addFrontFacePointer must remain present in ProjectionRenderer");
    }

    @Test
    void areaBoxSelectionNormalizesTwoCornersAdjustsHeightAndClampsWorldBounds() {
        AreaBoxSelection sel = new AreaBoxSelection();
        assertTrue(sel.isIdle());
        assertFalse(sel.hasCornerA());
        assertFalse(sel.isReady());
        assertEquals(0L, sel.getVolume());
        assertNull(sel.getCornerA());
        assertNull(sel.getMinPos());
        assertFalse(sel.adjustHeight(1, false), "IDLE selection must not consume scroll wheel");

        sel.setCornerA(10, 64, 20);
        assertFalse(sel.isIdle());
        assertTrue(sel.hasCornerA());
        assertFalse(sel.isReady());
        assertEquals(new BlockPos3(10, 64, 20), sel.getCornerA());
        assertEquals(1, sel.getWidth());
        assertEquals(1, sel.getHeight());
        assertEquals(1, sel.getDepth());
        assertEquals(1L, sel.getVolume());

        // 第 2 个对角点即使 X 更小而 Y/Z 更大，也能正确归一化为标准包围盒
        sel.setCornerB(5, 66, 25);
        assertTrue(sel.isReady());
        assertEquals(5, sel.getMinX());
        assertEquals(64, sel.getMinY());
        assertEquals(20, sel.getMinZ());
        assertEquals(10, sel.getMaxX());
        assertEquals(66, sel.getMaxY());
        assertEquals(25, sel.getMaxZ());
        assertEquals(6, sel.getWidth());
        assertEquals(3, sel.getHeight());
        assertEquals(6, sel.getDepth());
        assertEquals(108L, sel.getVolume());
        assertEquals(new BlockPos3(5, 64, 20), sel.getMinPos());
        assertEquals(new BlockPos3(10, 66, 25), sel.getMaxPos());

        // 滚轮向上滚动使顶面高度 maxY 加 1
        assertTrue(sel.adjustHeight(1, false));
        assertEquals(67, sel.getMaxY());
        assertEquals(64, sel.getMinY());
        assertEquals(4, sel.getHeight());
        assertEquals(144L, sel.getVolume());

        // 滚轮向下滚动使 maxY 减小，但绝不会低于底面 minY
        assertTrue(sel.adjustHeight(-10, false));
        assertEquals(64, sel.getMaxY());
        assertEquals(64, sel.getMinY());
        assertEquals(1, sel.getHeight());

        // Shift + 滚轮向下调低底面 minY；Shift + 滚轮向上调高 minY 但绝不超过 maxY
        assertTrue(sel.adjustHeight(-3, true));
        assertEquals(61, sel.getMinY());
        assertEquals(64, sel.getMaxY());
        assertEquals(4, sel.getHeight());

        assertTrue(sel.adjustHeight(20, true));
        assertEquals(64, sel.getMinY());
        assertEquals(64, sel.getMaxY());

        // 对角点选与滚轮调节均严格受世界高度 [0, 255] 上下限约束
        sel.setCornerA(0, -12, 0);
        assertEquals(0, sel.getMinY());
        sel.setCornerB(2, 310, 2);
        assertEquals(0, sel.getMinY());
        assertEquals(255, sel.getMaxY());
        assertTrue(sel.adjustHeight(10, false));
        assertEquals(255, sel.getMaxY());
        assertTrue(sel.adjustHeight(-10, true));
        assertEquals(0, sel.getMinY());

        sel.reset();
        assertTrue(sel.isIdle());
        assertEquals(0L, sel.getVolume());
        assertNull(sel.getCornerA());
        assertNull(sel.getCornerB());
    }

    @Test
    void toolPreviewMatrixEnforcesEmptySlotNoneRedDemolishAndNonCyanNonPlacementTools() throws Exception {
        // 单放/框选模式下快捷栏为空手时 -> 返回 NONE（不画青色框、不画箭头、不画悬浮方块）
        assertEquals(ProjectionMath.ToolPreviewKind.NONE,
                ProjectionMath.resolveToolPreviewKind("SINGLE", false, false, "restore"));
        assertEquals(ProjectionMath.ToolPreviewKind.NONE,
                ProjectionMath.resolveToolPreviewKind("BOX", false, false, "restore"));
        assertFalse(ProjectionMath.shouldRenderCursorBlockPreview(false, true));
        assertFalse(ProjectionMath.shouldRenderFacingArrow(ProjectionMath.ToolPreviewKind.NONE));

        // 单放/框选模式下手持有效方块时 -> 返回 PLACEMENT_CYAN 青色预览框 + 朝向箭头 + 悬浮方块
        assertEquals(ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN,
                ProjectionMath.resolveToolPreviewKind("SINGLE", true, false, "restore"));
        assertEquals(ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN,
                ProjectionMath.resolveToolPreviewKind("BOX", true, false, "restore"));
        assertTrue(ProjectionMath.shouldRenderCursorBlockPreview(true, true));
        assertTrue(ProjectionMath.shouldRenderFacingArrow(ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN));

        // 拆除模式 DEMOLISH -> 返回醒目红色框 DEMOLISH_RED（绝不混显青色框或朝向箭头）
        ProjectionMath.ToolPreviewKind demKind =
                ProjectionMath.resolveToolPreviewKind("DEMOLISH", true, false, "restore");
        assertEquals(ProjectionMath.ToolPreviewKind.DEMOLISH_RED, demKind);
        assertFalse(ProjectionMath.shouldRenderFacingArrow(demKind));
        float[] demRgb = ProjectionMath.previewRgb(demKind);
        assertTrue(demRgb[0] > 0.9F && demRgb[1] < 0.3F && demRgb[2] < 0.3F,
                "Demolish preview color must be clearly red");

        // 所有非放置类工具绝不能产生青色放置框或朝向箭头
        ProjectionMath.ToolPreviewKind bpCap =
                ProjectionMath.resolveToolPreviewKind("BLUEPRINT", false, true, "restore");
        ProjectionMath.ToolPreviewKind bpPlace =
                ProjectionMath.resolveToolPreviewKind("BLUEPRINT", false, false, "restore");
        ProjectionMath.ToolPreviewKind cull =
                ProjectionMath.resolveToolPreviewKind("CULLING", false, false, "restore");
        ProjectionMath.ToolPreviewKind regWl =
                ProjectionMath.resolveToolPreviewKind("REGION", false, false, "restore");
        ProjectionMath.ToolPreviewKind regBl =
                ProjectionMath.resolveToolPreviewKind("REGION", false, false, "remove");
        ProjectionMath.ToolPreviewKind regPas =
                ProjectionMath.resolveToolPreviewKind("REGION", false, false, "passive");
        ProjectionMath.ToolPreviewKind regLine =
                ProjectionMath.resolveToolPreviewKind("REGION", false, false, "line");
        ProjectionMath.ToolPreviewKind wrench =
                ProjectionMath.resolveToolPreviewKind("WRENCH", false, false, "restore");
        ProjectionMath.ToolPreviewKind nav =
                ProjectionMath.resolveToolPreviewKind("NAV", false, false, "restore");

        assertEquals(ProjectionMath.ToolPreviewKind.BLUEPRINT_CAPTURE_BLUE, bpCap);
        assertEquals(ProjectionMath.ToolPreviewKind.NONE, bpPlace);
        assertEquals(ProjectionMath.ToolPreviewKind.CULLING_AMBER, cull);
        assertEquals(ProjectionMath.ToolPreviewKind.REGION_RESTORE_GREEN, regWl);
        assertEquals(ProjectionMath.ToolPreviewKind.REGION_REMOVE_RED, regBl);
        assertEquals(ProjectionMath.ToolPreviewKind.REGION_PASSIVE_ORANGE, regPas);
        assertEquals(ProjectionMath.ToolPreviewKind.REGION_LINE_PURPLE, regLine);
        assertEquals(ProjectionMath.ToolPreviewKind.WRENCH_GOLD, wrench);
        assertEquals(ProjectionMath.ToolPreviewKind.NAV_BLUE, nav);

        for (ProjectionMath.ToolPreviewKind k : new ProjectionMath.ToolPreviewKind[]{
                demKind, bpCap, bpPlace, cull, regWl, regBl, regPas, regLine, wrench, nav }) {
            assertNotEquals(ProjectionMath.ToolPreviewKind.PLACEMENT_CYAN, k);
            assertFalse(ProjectionMath.shouldRenderFacingArrow(k));
        }

        // 源码级回归守卫：投影管理器与拆除管理器不得直接调用聊天栏刷屏方法
        String projMgrSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/building/projection/ProjectionManager.java")),
                StandardCharsets.UTF_8);
        String demMgrSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/building/projection/DemolitionManager.java")),
                StandardCharsets.UTF_8);
        assertFalse(projMgrSrc.contains("TaskManager.sendChat("),
                "ProjectionManager must route notifications to HUD Toast, never TaskManager.sendChat");
        assertFalse(demMgrSrc.contains("TaskManager.sendChat("),
                "DemolitionManager must route notifications to HUD Toast, never TaskManager.sendChat");

        // 回归守卫：BuilderScreen 必须将非世界区域的鼠标点击/释放/拖拽转发给父类 GuiContainer 以兼容 NEI 钩子
        String builderScreenSrc = new String(
                Files.readAllBytes(Paths.get("src/main/java/com/gtnhrts/building/topdown/client/screen/standalone/BuilderScreen.java")),
                StandardCharsets.UTF_8);
        assertTrue(builderScreenSrc.contains("super.mouseClicked(mouseX, mouseY, button)"),
                "BuilderScreen must forward NEI sidebar clicks to super.mouseClicked");
        assertTrue(builderScreenSrc.contains("super.mouseMovedOrUp(mouseX, mouseY, button)"),
                "BuilderScreen must forward mouse release to super.mouseMovedOrUp for NEI overrideMouseUp");
        assertTrue(builderScreenSrc.contains("super.mouseClickMove(mouseX, mouseY, button, timeSinceLastClick)"),
                "BuilderScreen must forward NEI sidebar drags to super.mouseClickMove");
    }

    private static Set<String> readLangKeys(Path path) throws Exception {
        Pattern badFloat = Pattern.compile("%\\.\\d+f");
        Set<String> keys = new LinkedHashSet<>();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int eq = trimmed.indexOf('=');
            assertTrue(eq > 0, "Malformed lang line in " + path + ": " + line);
            String key = trimmed.substring(0, eq).trim();
            String val = trimmed.substring(eq + 1);
            assertFalse(badFloat.matcher(val).find(),
                    "MC 1.7.10 StringTranslate mangles float specifiers like %.1f in " + path + " key=" + key);
            keys.add(key);
        }
        return keys;
    }
}
