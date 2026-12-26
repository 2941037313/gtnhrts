package com.gtnhrts.rts.test.archcore.build.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.*;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class StageSplitTest {
    static final ItemKey IRON = ItemKey.of("test:iron", 0, "");
    static final ItemKey GOLD = ItemKey.of("test:gold", 0, "");
    static final Pivot PIVOT = new Pivot(new GridPos(0, 0, 0));
    static final Transform IDENTITY = new Transform(Face.EAST, Face.UP, 0);
    static final ArraySpec SINGLE = new ArraySpec(1, 1, 1, new GridPos(1, 0, 0), false);

    static GridPos pos(int x) { return new GridPos(x, 0, 0); }

    static PlacementCell cell(int x, String group) {
        return new PlacementCell(pos(x), pos(0), 0, CellAction.PLACE, "test:block", 0, Map.of(),
                StructureRole.CASING, group == null ? "" : group);
    }

    static List<PlacementCell> cells(int start, int count, String group) {
        List<PlacementCell> list = new ArrayList<>();
        for (int i = 0; i < count; i++) list.add(cell(start + i, group));
        return list;
    }

    static BuildStep step(int index, BuildStepKind kind, List<PlacementCell> cells, Set<Integer> deps,
            boolean atomic, Map<ItemKey, Integer> cost) {
        return new BuildStep(index, kind, cells, deps, atomic, cost);
    }

    static BuildStep step(int index, BuildStepKind kind, List<PlacementCell> cells, Set<Integer> deps,
            Map<ItemKey, Integer> cost) {
        return step(index, kind, cells, deps, false, cost);
    }

    static BuildPlan plan(String id, int dimension, long revision, List<BuildStep> steps) {
        return new BuildPlan(id, "source-" + id, dimension, pos(0), PIVOT, IDENTITY, SINGLE, steps,
                Map.of(IRON, 1), List.of(), "planhash-" + id, revision);
    }

    static BuildSite site(BuildPlan plan) {
        return new BuildSite("site-1", plan.dimension(), plan.anchorCell(), plan.anchorCell(),
                plan.anchorCell(), plan.worldRevision(), plan.worldRevision(), true);
    }

    static ProjectionCell pc(PlacementCell cell, int stepIndex, BuildStepKind kind, ProjectionStatus status,
            ProjectionReason reason, String code, String detail) {
        return new ProjectionCell(cell.target(), cell.sourceLocal(), cell.copyIndex(), stepIndex, kind,
                cell.action(), cell.expectedBlockId(), cell.expectedMeta(), cell.expectedConfig(), cell.role(),
                cell.group(), status, reason, code == null ? "" : code, detail == null ? "" : detail);
    }

    static ProjectionModel model(BuildPlan plan, int dimension, long revision, List<ProjectionCell> cells,
            Map<ItemKey, Integer> required, Map<ItemKey, Integer> available, boolean stale, boolean materialKnown) {
        LinkedHashMap<GridPos, ProjectionCell> map = new LinkedHashMap<>();
        for (ProjectionCell cell : cells) map.put(cell.target(), cell);
        List<GridPos> blocked = new ArrayList<>();
        for (Map.Entry<GridPos, ProjectionCell> entry : map.entrySet())
            if (entry.getValue().status() == ProjectionStatus.BLOCKED) blocked.add(entry.getKey());
        Map<ItemKey, Integer> missing = new TreeMap<>(Comparator.comparing(ItemKey::canonical));
        for (Map.Entry<ItemKey, Integer> e : required.entrySet()) {
            int gap = Math.max(0, e.getValue() - available.getOrDefault(e.getKey(), 0));
            if (gap > 0 || missing.containsKey(e.getKey())) missing.put(e.getKey(), gap);
        }
        return new ProjectionModel(plan.planId(), plan.planHash(), revision, dimension, map, required, available,
                missing, blocked, stale, materialKnown, List.of(),
                ProjectionSummary.of(map.values(), stale, materialKnown), "modelhash-" + plan.planId());
    }

    static List<ProjectionCell> placeable(BuildPlan plan, ProjectionStatus status) {
        List<ProjectionCell> cells = new ArrayList<>();
        for (BuildStep step : plan.steps())
            for (PlacementCell cell : step.cells())
                cells.add(pc(cell, step.index(), step.kind(), status,
                        status == ProjectionStatus.ALREADY_MATCHED ? ProjectionReason.ALREADY_MATCHED
                                : ProjectionReason.ACTIONABLE, "", status == ProjectionStatus.ALREADY_MATCHED
                                ? "already-matched" : "placeable"));
        return cells;
    }

    static WorkOrderRequest request(BuildPlan plan, ProjectionModel model, StagePolicy policy) {
        return new WorkOrderRequest(plan, site(plan), model, policy, List.of(), 100L);
    }

    static WorkOrderRequest request(BuildPlan plan, ProjectionModel model) {
        return request(plan, model, StagePolicy.defaults());
    }

    @Test
    void dependencyRegionsKindsAndCapacitySplitInDeterministicOrder() {
        List<BuildStep> steps = List.of(
                step(0, BuildStepKind.PLACE, cells(0, 1, "gA"), Set.of(), Map.of(IRON, 1)),
                step(1, BuildStepKind.PLACE, cells(1, 1, "gA"), Set.of(0), Map.of(IRON, 2)),
                step(2, BuildStepKind.PLACE, cells(10, 2, "gB"), Set.of(), Map.of(IRON, 3)),
                step(3, BuildStepKind.CONFIGURE, cells(12, 1, "gB"), Set.of(), Map.of()),
                step(4, BuildStepKind.PLACE, cells(20, 1, "gC"), Set.of(1), Map.of(IRON, 4)));
        BuildPlan plan = plan("p-stage", 0, 7L, steps);
        ProjectionModel model = model(plan, 0, 7L, placeable(plan, ProjectionStatus.PLACEABLE),
                Map.of(IRON, 7), Map.of(), false, true);
        StageSplitter.Result result = new StageSplitter().analyze(request(plan, model));
        assertFalse(result.stale());
        assertTrue(result.deferredSteps().isEmpty());
        List<BuildStage> stages = result.stages();
        assertEquals(List.of(StageKind.DEPENDENCY, StageKind.REGION, StageKind.PHASE, StageKind.DEPENDENCY, StageKind.DEPENDENCY),
                stages.stream().map(BuildStage::kind).toList());
        assertEquals(List.of(List.of(0), List.of(2), List.of(3), List.of(1), List.of(4)),
                stages.stream().map(BuildStage::stepIndexes).toList());
        assertEquals(List.of(Set.of(), Set.of(), Set.of(), Set.of(0), Set.of(3)),
                stages.stream().map(BuildStage::dependsOn).toList());
        assertEquals(List.of(1, 2, 1, 1, 1), stages.stream().map(BuildStage::cellCount).toList());
        for (int i = 0; i < stages.size(); i++) {
            assertEquals(i, stages.get(i).index());
            assertTrue(stages.get(i).stageId().startsWith("s" + i + "-"));
            assertEquals(0, stages.get(i).blockedCells());
            assertTrue(stages.get(i).stageId().matches("s[0-9]+-[A-Z]+-[A-Za-z0-9_.-]+"));
            for (Integer dep : stages.get(i).dependsOn()) assertTrue(dep < i);
        }
        assertEquals(Map.of(IRON, 1), stages.get(0).materialCost());
        assertEquals(Map.of(IRON, 2), stages.get(3).materialCost());
        assertEquals(Map.of(), stages.get(2).materialCost());
    }

    @Test
    void maxCellsSplitsBetweenStepsButNeverInsideAStepEvenWhenAtomic() {
        List<BuildStep> steps = List.of(
                step(0, BuildStepKind.PLACE, cells(0, 3, "gA"), Set.of(), Map.of()),
                step(1, BuildStepKind.PLACE, cells(3, 2, "gA"), Set.of(), Map.of()));
        BuildPlan plan = plan("p-cap", 0, 1L, steps);
        ProjectionModel model = model(plan, 0, 1L, placeable(plan, ProjectionStatus.PLACEABLE),
                Map.of(), Map.of(), false, true);
        List<BuildStage> small = new StageSplitter().split(request(plan, model, new StagePolicy(4, true, true)));
        assertEquals(2, small.size());
        assertEquals(List.of(List.of(0), List.of(1)), small.stream().map(BuildStage::stepIndexes).toList());
        assertEquals(List.of(3, 2), small.stream().map(BuildStage::cellCount).toList());
        assertEquals(List.of(StageKind.DEPENDENCY, StageKind.PHASE), small.stream().map(BuildStage::kind).toList());
        List<BuildStage> large = new StageSplitter().split(request(plan, model, new StagePolicy(10, true, true)));
        assertEquals(1, large.size());
        assertEquals(5, large.get(0).cellCount());
        assertEquals(List.of(List.of(0, 1)), large.stream().map(BuildStage::stepIndexes).toList());

        BuildStep huge = step(0, BuildStepKind.PLACE, cells(0, 10, "gX"), Set.of(), true, Map.of());
        BuildPlan hugePlan = plan("p-huge", 0, 1L, List.of(huge));
        ProjectionModel hugeModel = model(hugePlan, 0, 1L, placeable(hugePlan, ProjectionStatus.PLACEABLE),
                Map.of(), Map.of(), false, true);
        List<BuildStage> hugeStages = new StageSplitter().split(request(hugePlan, hugeModel, new StagePolicy(4, true, true)));
        assertEquals(1, hugeStages.size());
        assertEquals(List.of(0), hugeStages.get(0).stepIndexes());
        assertEquals(10, hugeStages.get(0).cellCount());
        assertEquals(List.of(StageKind.DEPENDENCY), hugeStages.stream().map(BuildStage::kind).toList());
    }

    @Test
    void blockedAndOutOfRangeDeferTransitiveDependentsAndMapProjectionCodes() {
        BuildStep s0 = step(0, BuildStepKind.PLACE, cells(0, 1, "gA"), Set.of(), Map.of(IRON, 1));
        BuildStep s1 = step(1, BuildStepKind.PLACE, cells(1, 1, "gA"), Set.of(0), Map.of(IRON, 1));
        BuildStep s2 = step(2, BuildStepKind.PLACE, cells(2, 2, "gB"), Set.of(), Map.of(IRON, 1));
        BuildStep s3 = step(3, BuildStepKind.PLACE, cells(4, 1, "gC"), Set.of(2), Map.of(IRON, 1));
        BuildStep s4 = step(4, BuildStepKind.PLACE, cells(5, 1, "gC"), Set.of(), Map.of(IRON, 1));
        BuildPlan plan = plan("p-blocked", 0, 9L, List.of(s0, s1, s2, s3, s4));
        List<ProjectionCell> cells = new ArrayList<>();
        cells.add(pc(s0.cells().get(0), 0, s0.kind(), ProjectionStatus.BLOCKED,
                ProjectionReason.PROTECTION_DENIED, "RTS-BLD-017", "protection-denied"));
        cells.add(pc(s1.cells().get(0), 1, s1.kind(), ProjectionStatus.PLACEABLE, ProjectionReason.ACTIONABLE, "", "placeable"));
        cells.add(pc(s2.cells().get(0), 2, s2.kind(), ProjectionStatus.BLOCKED,
                ProjectionReason.CHUNK_UNLOADED, "RTS-BLD-016", "chunk-unloaded"));
        cells.add(pc(s2.cells().get(1), 2, s2.kind(), ProjectionStatus.OUT_OF_RANGE,
                ProjectionReason.OUT_OF_RANGE, "", "out-of-range"));
        cells.add(pc(s3.cells().get(0), 3, s3.kind(), ProjectionStatus.PLACEABLE, ProjectionReason.ACTIONABLE, "", "placeable"));
        cells.add(pc(s4.cells().get(0), 4, s4.kind(), ProjectionStatus.PLACEABLE, ProjectionReason.ACTIONABLE, "", "placeable"));
        ProjectionModel model = model(plan, 0, 9L, cells, Map.of(IRON, 5), Map.of(), false, true);
        StageSplitter.Result result = new StageSplitter().analyze(request(plan, model));
        assertEquals(List.of(0, 1, 2, 3), result.deferredSteps());
        assertEquals(1, result.stages().size());
        assertEquals(List.of(4), result.stages().get(0).stepIndexes());
        assertEquals(Set.of(), result.stages().get(0).dependsOn());
        assertTrue(result.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-017")
                && i.target().equals(Optional.of(pos(0))) && i.detail().equals("protection-denied:step=0")));
        assertTrue(result.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-016")
                && i.target().equals(Optional.of(pos(2))) && i.detail().equals("chunk-unloaded:step=2")));
        assertTrue(result.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-032")
                && i.target().equals(Optional.of(pos(3))) && i.detail().equals("out-of-range:step=2")));
        assertTrue(result.issues().stream().noneMatch(i -> i.target().equals(Optional.of(pos(1)))));
        assertFalse(result.issues().stream().anyMatch(i -> i.code().isEmpty()));
    }

    @Test
    void staleDimensionMismatchAndInvalidStepDagFailClosedWith035And015() {
        List<BuildStep> steps = List.of(
                step(0, BuildStepKind.PLACE, cells(0, 1, "gA"), Set.of(), Map.of(IRON, 1)),
                step(1, BuildStepKind.PLACE, cells(1, 1, "gA"), Set.of(0), Map.of(IRON, 1)));
        BuildPlan plan = plan("p-stale", 0, 4L, steps);
        ProjectionModel staleModel = model(plan, 0, 4L, placeable(plan, ProjectionStatus.PLACEABLE),
                Map.of(IRON, 2), Map.of(), true, true);
        WorkOrder stale = new WorkOrderPlanner().plan("o1", new TaskId(new UUID(0, 1)), request(plan, staleModel));
        assertTrue(stale.stale());
        assertTrue(stale.stages().isEmpty());
        assertEquals(List.of(0, 1), stale.deferredSteps());
        assertTrue(stale.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-035")));
        assertTrue(stale.productionNeeds().isEmpty());

        ProjectionModel dimModel = model(plan, 1, 4L, placeable(plan, ProjectionStatus.PLACEABLE),
                Map.of(IRON, 2), Map.of(), false, true);
        WorkOrder dim = new WorkOrderPlanner().plan("o2", new TaskId(new UUID(0, 2)), request(plan, dimModel));
        assertTrue(dim.stale());
        assertTrue(dim.stages().isEmpty());
        assertEquals(List.of(0, 1), dim.deferredSteps());
        assertTrue(dim.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-015")));
        assertTrue(dim.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-035")));

        BuildPlan invalidDag = plan("p-dag", 0, 4L, List.of(
                step(0, BuildStepKind.PLACE, cells(0, 1, "gA"), Set.of(), Map.of()),
                step(2, BuildStepKind.PLACE, cells(2, 1, "gA"), Set.of(), Map.of())));
        ProjectionModel invalidModel = model(invalidDag, 0, 4L, placeable(invalidDag, ProjectionStatus.PLACEABLE),
                Map.of(), Map.of(), false, true);
        WorkOrder invalid = new WorkOrderPlanner().plan("o3", new TaskId(new UUID(0, 3)), request(invalidDag, invalidModel));
        assertTrue(invalid.stale());
        assertTrue(invalid.stages().isEmpty());
        assertEquals(List.of(0, 2), invalid.deferredSteps());
        assertTrue(invalid.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-035")
                && i.detail().equals("invalid-dependencies")));
    }

    @Test
    void allMatchedAndKeepStepsAreExcludedButMixedStepsRemainStages() {
        PlacementCell keep = new PlacementCell(pos(9), pos(0), 0, CellAction.KEEP, "test:block", 0,
                Map.of(), StructureRole.CASING, "gD");
        List<BuildStep> steps = List.of(
                step(0, BuildStepKind.PLACE, cells(0, 1, "gA"), Set.of(), Map.of(IRON, 1)),
                step(1, BuildStepKind.PLACE, cells(4, 1, "gB"), Set.of(), Map.of(IRON, 1)),
                step(2, BuildStepKind.REMOVE, List.of(keep), Set.of(), Map.of()),
                step(3, BuildStepKind.PLACE, cells(6, 2, "gC"), Set.of(), Map.of(IRON, 2)));
        BuildPlan plan = plan("p-matched", 0, 2L, steps);
        List<ProjectionCell> cells = new ArrayList<>();
        cells.add(pc(steps.get(0).cells().get(0), 0, BuildStepKind.PLACE, ProjectionStatus.ALREADY_MATCHED,
                ProjectionReason.ALREADY_MATCHED, "", "already-matched"));
        cells.add(pc(steps.get(1).cells().get(0), 1, BuildStepKind.PLACE, ProjectionStatus.ALREADY_MATCHED,
                ProjectionReason.KEEP, "", "keep"));
        cells.add(pc(keep, 2, BuildStepKind.REMOVE, ProjectionStatus.ALREADY_MATCHED,
                ProjectionReason.KEEP, "", "keep"));
        cells.add(pc(steps.get(3).cells().get(0), 3, BuildStepKind.PLACE, ProjectionStatus.ALREADY_MATCHED,
                ProjectionReason.ALREADY_MATCHED, "", "already-matched"));
        cells.add(pc(steps.get(3).cells().get(1), 3, BuildStepKind.PLACE, ProjectionStatus.PLACEABLE,
                ProjectionReason.ACTIONABLE, "", "placeable"));
        ProjectionModel model = model(plan, 0, 2L, cells, Map.of(IRON, 4), Map.of(IRON, 2), false, true);
        List<BuildStage> stages = new StageSplitter().split(request(plan, model));
        assertEquals(1, stages.size());
        assertEquals(List.of(3), stages.get(0).stepIndexes());
        assertEquals(2, stages.get(0).cellCount());
        WorkOrder order = new WorkOrderPlanner().plan("om", new TaskId(new UUID(0, 4)), request(plan, model));
        assertEquals(List.of(), order.deferredSteps());
        assertFalse(order.stale());
    }
}
