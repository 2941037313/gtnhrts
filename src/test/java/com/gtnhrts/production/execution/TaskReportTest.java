package com.gtnhrts.production.execution;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static com.gtnhrts.production.execution.TaskReport.State.*;
import static org.junit.jupiter.api.Assertions.*;

class TaskReportTest {
    private final ItemKey target = ItemKey.of("test:plate", 0, "Plate");
    private final WorldStation station = WorldStation.gtMachine(new BlockPos3(18, 65, 73), "press", "Press", 3, 1, -1);
    private final RecipeStep recipe = new RecipeStep("plate", RecipeStep.Kind.GT_MACHINE, "press",
            2, -1, 600, List.of(), List.of(), false, target, 1, List.of());
    private final ProductionPlan.PlannedStage stage = new ProductionPlan.PlannedStage(0, recipe, station, 16, 16, Map.of(), List.of());
    private final ProductionPlan plan = ProductionPlan.ok(target, 16, List.of(stage), Map.of(), Map.of(), null);

    @Test
    void stationFailureIncludesScannedTierAndPreservesTheOriginalReason(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) {
        var root = new RecipeTreeNode(target, 16, 0, 0, recipe, null, 16, false, true, "Missing press", List.of());
        var failed = ProductionPlan.fail(target, 16, Map.of(),
                com.gtnhrts.production.recipe.ProductionPlanner.collectLeafMissingRequirements(root), root, "generic");
        var access = com.gtnhrts.world.StorageAccessConfig.createIsolatedForTest(dir.resolve("access.properties").toFile());
        var lv = WorldStation.gtMachine(station.pos, "press", "LV Press", 1, 500, -1);
        var report = TaskReport.planning(target, 16, failed, "", true, r ->
                com.gtnhrts.production.recipe.StationDiagnostics.explain(r, List.of(lv), access, station.pos));
        assertEquals(HELD, report.state());
        assertTrue(report.reason().contains("MV T2") && report.reason().contains("LV T1"), report.reason());
        assertTrue(report.step().contains("Plate"));
        assertEquals("Missing press", report.detail());
        assertTrue(TaskReport.resumeBlocker(failed).contains("Missing press"));
    }

    @Test
    void unavailableRecipeKeepsThePlannerExplanation() {
        var root = RecipeTreeNode.missingLeaf(target, 16, 16, false, "Pinned recipe unavailable");
        var failed = ProductionPlan.fail(target, 16, Map.of(), List.of(), root, "generic");
        var report = TaskReport.planning(target, 16, failed, "", true, r -> fail("No station lookup"));
        assertEquals(root.statusNote, report.reason());
        assertEquals(failed.availabilitySummary(), TaskReport.resumeBlocker(failed));
    }

    @Test
    void missingInputReportsActualDeficitAndParentBranch() {
        var oxygen = ItemKey.fluid("oxygen", "Oxygen");
        var iron = ItemKey.of("test:iron", 0, "Iron");
        var gap = RecipeTreeNode.missingLeaf(oxygen, 32000, 24000, false, "");
        var root = new RecipeTreeNode(target, 16, 0, 0, recipe, station, 16, false, true, "", List.of(gap));
        var failed = ProductionPlan.fail(target, 16, Map.of(), List.of(
                new ProductionPlan.MissingRequirement(oxygen, 8000, ""),
                new ProductionPlan.MissingRequirement(iron, 3, "")), root, "generic error");
        var report = TaskReport.planning(target, 16, failed, "", true, r -> fail("No missing station"));
        assertEquals(HELD, report.state());
        assertTrue(report.step().contains("Plate"));
        assertTrue(report.step().contains("Oxygen"));
        assertTrue(report.reason().contains("8000 L"));
        assertTrue(TaskReport.resumeBlocker(failed).contains("Oxygen 8000 L"));
        assertTrue(report.detail().contains("Iron ×3"));
        assertFalse(report.advice().isBlank());
    }

    @Test
    void transientNavigationFailureRetainsRouteAndDoesNotBecomeAStoppedOrderOnRetry() {
        String path = "(3,64,9) → (18,65,73)";
        var held = TaskReport.problem(HELD, "Plate ×16", "Fetch", "Cannot path to chest: No valid path found", path);
        assertTrue(held.stopped());
        assertTrue(held.detail().contains(path));
        assertTrue(held.detail().contains("chest"));
        var retry = held.retry(2);
        assertFalse(retry.stopped());
        assertEquals(RETRYING, retry.state());
        assertTrue(retry.advice().contains("2"));
        assertEquals(held.detail(), retry.detail());
        assertFalse(TaskReport.position(WorldStation.AE2_WIRELESS_POS).contains("-1000"));
    }

    @Test
    void activityAndCollectionAreIndependentObservations() {
        var run = new ActiveMachineRun(stage, station, 0);
        run.loadedOnce = true;
        assertFalse(JobReports.machine(plan, run, 1).alert());
        var unknown = JobReports.machine(plan, run, 150);
        assertEquals(WAITING, unknown.state());
        assertFalse(unknown.reason().contains("断电"));
        assertFalse(unknown.reason().toLowerCase().contains("power"));
        run.observeActivity(1, 152);
        assertFalse(JobReports.machine(plan, run, 2000).alert());
        run.observeActivity(0, 2001);
        run.collectedOutput = 4;
        run.emptyCollectVisits = 2;
        var blocked = JobReports.machine(plan, run, 2004);
        assertEquals(WAITING, blocked.state());
        assertTrue(blocked.step().contains("#1/1"));
        assertTrue(blocked.step().contains(station.pos.toString()));
        assertTrue(blocked.detail().contains("4/16"));
        assertNotEquals(unknown.reason(), blocked.reason());
        run.waitingOutputFluidName = "oxygen";
        run.waitingForCellsVisits = 2;
        assertTrue(JobReports.machine(plan, run, 2006).reason().contains("oxygen"));
        run.outputBlockedByInventory = true;
        assertFalse(JobReports.machine(plan, run, 2007).reason().contains("oxygen"));
    }

    @Test
    void dispatchBudgetHasNumbersButDoesNotClaimTheMachineHasNoPower() {
        var report = JobReports.budget(plan, stage, station, 640, 512, "EU/t");
        assertEquals(WAITING, report.state());
        assertTrue(report.reason().contains("640 > 512 EU/t"));
        assertTrue(report.step().contains("Press"));
        assertFalse(report.stopped());
    }

    @Test
    void independentFailuresDoNotEraseAHeldOrder() {
        var cache = new TaskReportMemory();
        var held = TaskReport.problem(HELD, "Plate", "Load", "Missing inputs", "");
        var mining = TaskReport.problem(FAILED, "Mining", "Approach", "No valid path", "");
        cache.remember(held, "abc", 0);
        cache.remember(mining, null, 1000);
        assertSame(mining, cache.read(1100, "abc"::equals));
        assertSame(held, cache.read(31000, "abc"::equals));
        cache.remember(mining, null, 32000);
        cache.clearTemporary();
        assertSame(held, cache.read(32010, "abc"::equals));
    }

    @Test
    void storageTimeoutKeepsTheTargetAndAttemptCountAndDiffersFromMachineFailures() {
        for (String name : List.of("储物容器", "Storage", "Mill Input Port", "蒸汽锤 输出口")) {
            String raw = "Timed out opening GUI of " + name + " @(-495, 63, -1020) (4 attempts)";
            var held = TaskReport.problem(HELD, "Plate", "Fetch", raw, "");
            assertTrue(held.advice().contains("开箱权限") || held.advice().contains("permissions"));
            assertFalse(held.advice().contains("storageOpenTimeoutTicks"), "普通提示不要求修改调试参数");
            assertTrue(held.detail().contains(raw));
        }
        var mill = TaskReport.problem(HELD, "Plate", "Load", "Timed out opening GUI of Mill", "");
        assertFalse(mill.advice().contains("storageOpenTimeoutTicks"));
    }

    @Test
    void stoppedOrderOutlivesTemporaryNoticesUntilRemovedOrResumed() {
        var cache = new TaskReportMemory();
        var stopped = TaskReport.problem(HELD, "Plate", "Load", "GUI closed during input loading", "");
        cache.remember(stopped, "abc", 0);
        assertSame(stopped, cache.read(120_000, "abc"::equals));
        assertNull(cache.read(120_001, "other"::equals));
        cache.remember(stopped, "abc", 5);
        cache.clear();
        assertNull(cache.read(6, id -> true));
        cache.remember(stopped, null, 1000);
        assertSame(stopped, cache.read(29000, id -> false));
        assertNull(cache.read(31000, id -> false));
    }
}
