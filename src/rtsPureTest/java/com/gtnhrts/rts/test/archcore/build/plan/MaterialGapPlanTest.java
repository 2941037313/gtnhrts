package com.gtnhrts.rts.test.archcore.build.plan;

import static com.gtnhrts.rts.test.archcore.build.plan.StageSplitTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.*;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class MaterialGapPlanTest {
    private static BuildPlan twoStagePlan() {
        return plan("p-material", 0, 3L, List.of(
                step(0, BuildStepKind.PLACE, cells(0, 1, "gA"), Set.of(), Map.of(IRON, 3, GOLD, 1)),
                step(1, BuildStepKind.PLACE, cells(1, 1, "gB"), Set.of(), Map.of(IRON, 2, GOLD, 4))));
    }

    @Test
    void knownProjectionDrivesGapsAndOneNeedPerMissingKey() {
        BuildPlan plan = twoStagePlan();
        ProjectionModel model = model(plan, 0, 3L, placeable(plan, ProjectionStatus.MISSING_MATERIAL),
                Map.of(IRON, 5, GOLD, 5), Map.of(IRON, 3, GOLD, 1), false, true);
        WorkOrderRequest request = request(plan, model);
        StageSplitter.Result split = new StageSplitter().analyze(request);
        MaterialGapPlan gapPlan = new MaterialGapPlanner().compute(request, split.stages());
        assertTrue(gapPlan.known());
        assertEquals(Map.of(IRON, 5, GOLD, 5), gapPlan.required());
        assertEquals(Map.of(IRON, 3, GOLD, 1), gapPlan.available());
        assertEquals(Map.of(IRON, 2, GOLD, 4), gapPlan.missing());
        assertEquals(2, gapPlan.gaps().size());
        assertEquals(2, gapPlan.productionNeeds().size());
        MaterialGap iron = gapPlan.gaps().stream().filter(g -> g.key().equals(IRON)).findFirst().orElseThrow();
        assertEquals(new MaterialGap(IRON, 5, 3, 2, List.of(0, 1)), iron);
        MaterialGap gold = gapPlan.gaps().stream().filter(g -> g.key().equals(GOLD)).findFirst().orElseThrow();
        assertEquals(new MaterialGap(GOLD, 5, 1, 4, List.of(0, 1)), gold);
        ProductionNeed ironNeed = gapPlan.productionNeeds().stream().filter(n -> n.key().equals(IRON)).findFirst().orElseThrow();
        assertEquals(2, ironNeed.amount());
        assertEquals(new Goal(IRON, 2), ironNeed.goal());
        assertEquals(List.of(0, 1), ironNeed.stageIndexes());
        ProductionNeed goldNeed = gapPlan.productionNeeds().stream().filter(n -> n.key().equals(GOLD)).findFirst().orElseThrow();
        assertEquals(4, goldNeed.amount());
        assertEquals(new Goal(GOLD, 4), goldNeed.goal());
        assertEquals(List.of(0, 1), goldNeed.stageIndexes());
        assertFalse(gapPlan.required().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> gapPlan.required().clear());
        assertThrows(UnsupportedOperationException.class, () -> gapPlan.gaps().clear());
        assertThrows(UnsupportedOperationException.class, () -> gapPlan.productionNeeds().clear());

        WorkOrder order = new WorkOrderPlanner().plan("o-gap", new TaskId(new UUID(0, 9)),
                new WorkOrderRequest(plan, site(plan), model, StagePolicy.defaults(), List.of(), 42L));
        assertFalse(order.stale());
        assertTrue(order.materialKnown());
        assertEquals(Map.of(IRON, 2, GOLD, 4), order.missing());
        assertEquals(gapPlan.productionNeeds(), order.productionNeeds());
        assertEquals(gapPlan.gaps(), order.gaps());
        assertEquals(0, order.deferredSteps().size());
        assertTrue(order.issues().isEmpty());
    }

    @Test
    void sufficientStockAndZeroMissingKeysProduceNoGapsOrNeeds() {
        BuildPlan plan = twoStagePlan();
        ProjectionModel model = model(plan, 0, 3L, placeable(plan, ProjectionStatus.PLACEABLE),
                Map.of(IRON, 5, GOLD, 5), Map.of(IRON, 5, GOLD, 7), false, true);
        WorkOrderRequest request = request(plan, model);
        MaterialGapPlan gapPlan = new MaterialGapPlanner().compute(request, new StageSplitter().split(request));
        assertTrue(gapPlan.known());
        assertTrue(gapPlan.gaps().isEmpty());
        assertTrue(gapPlan.productionNeeds().isEmpty());
        assertEquals(Map.of(), gapPlan.missing());
        WorkOrder order = new WorkOrderPlanner().plan("o-enough", new TaskId(new UUID(0, 10)),
                new WorkOrderRequest(plan, site(plan), model, StagePolicy.defaults(), List.of(), 7L));
        assertFalse(order.stale());
        assertTrue(order.productionNeeds().isEmpty());
        assertTrue(order.issues().stream().noneMatch(i -> i.code().equals("RTS-BLD-033")));
    }

    @Test
    void unknownMaterialNeverInventsGapsOrNeedsAndReports033StockUnknown() {
        BuildPlan plan = twoStagePlan();
        ProjectionModel unknown = model(plan, 0, 3L, placeable(plan, ProjectionStatus.PLACEABLE),
                Map.of(IRON, 5, GOLD, 5), Map.of(), false, false);
        WorkOrderRequest request = request(plan, unknown);
        MaterialGapPlan gapPlan = new MaterialGapPlanner().compute(request, new StageSplitter().split(request));
        assertFalse(gapPlan.known());
        assertTrue(gapPlan.gaps().isEmpty());
        assertTrue(gapPlan.productionNeeds().isEmpty());
        assertEquals(Map.of(IRON, 5, GOLD, 5), gapPlan.required());
        assertEquals(Map.of(), gapPlan.available());
        assertEquals(Map.of(IRON, 5, GOLD, 5), gapPlan.missing());
        WorkOrder order = new WorkOrderPlanner().plan("o-unknown", new TaskId(new UUID(0, 11)),
                new WorkOrderRequest(plan, site(plan), unknown, StagePolicy.defaults(), List.of(), 8L));
        assertFalse(order.stale());
        assertFalse(order.materialKnown());
        assertTrue(order.gaps().isEmpty());
        assertTrue(order.productionNeeds().isEmpty());
        assertEquals(Map.of(IRON, 5, GOLD, 5), order.required());
        assertEquals(Map.of(), order.available());
        assertEquals(Map.of(IRON, 5, GOLD, 5), order.missing());
        assertTrue(order.issues().contains(new WorkOrderIssue("RTS-BLD-033", -1, Optional.empty(), "stock-unknown")));
        assertEquals(1, order.issues().stream().filter(i -> i.code().equals("RTS-BLD-033")).count());
    }

    @Test
    void staleProjectionSuppressesProductionNeedsAndBlocksExecution() {
        BuildPlan plan = twoStagePlan();
        ProjectionModel stale = model(plan, 0, 3L, placeable(plan, ProjectionStatus.PLACEABLE),
                Map.of(IRON, 5, GOLD, 5), Map.of(IRON, 3, GOLD, 1), true, true);
        WorkOrderRequest request = request(plan, stale);
        MaterialGapPlan gapPlan = new MaterialGapPlanner().compute(request, new StageSplitter().split(request));
        assertFalse(gapPlan.known());
        assertTrue(gapPlan.productionNeeds().isEmpty());
        assertTrue(gapPlan.gaps().isEmpty());
        WorkOrder order = new WorkOrderPlanner().plan("o-stale", new TaskId(new UUID(0, 12)),
                new WorkOrderRequest(plan, site(plan), stale, StagePolicy.defaults(), List.of(), 9L));
        assertTrue(order.stale());
        assertTrue(order.stages().isEmpty());
        assertTrue(order.productionNeeds().isEmpty());
        assertTrue(order.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-035")));
    }

    @Test
    void gapAndNeedRecordsRejectInconsistentAmounts() {
        assertThrows(IllegalArgumentException.class, () -> new MaterialGap(IRON, 5, 3, 3, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MaterialGap(IRON, 5, 3, 2, List.of(-1)));
        assertThrows(IllegalArgumentException.class, () -> new ProductionNeed(IRON, 2, new Goal(GOLD, 2), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProductionNeed(IRON, 2, new Goal(IRON, 3), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ProductionNeed(IRON, 0, new Goal(IRON, 0), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MaterialGapPlan(true, Map.of(IRON, 5), Map.of(),
                Map.of(), List.of(new MaterialGap(IRON, 5, 0, 5, List.of())), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new MaterialGapPlan(false, Map.of(), Map.of(), Map.of(),
                List.of(new MaterialGap(IRON, 5, 0, 5, List.of())), List.of()));
        MaterialGap gap = new MaterialGap(IRON, 5, 0, 5, List.of(2, 0, 2));
        assertEquals(List.of(0, 2), gap.stageIndexes());
        assertThrows(UnsupportedOperationException.class, () -> gap.stageIndexes().clear());
    }
}
