package com.gtnhrts.rts.test.archcore.build.plan;

import static com.gtnhrts.rts.test.archcore.build.plan.StageSplitTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.BuildStepKind;
import com.gtnhrts.rts.api.build.ProjectionStatus;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.*;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProductionNeedTest {
    @Test
    void oneOrderedNeedPerMissingKeyWithExactRemainingGoalAndStages() {
        ItemKey emerald = ItemKey.of("test:emerald", 0, "");
        ItemKey diamond = ItemKey.of("test:diamond", 0, "");
        BuildPlan plan = plan("p-needs", 0, 8L, List.of(
                step(0, BuildStepKind.PLACE, cells(0, 1, "gA"), Set.of(), Map.of(IRON, 4, diamond, 2)),
                step(1, BuildStepKind.PLACE, cells(1, 1, "gB"), Set.of(0), Map.of(IRON, 2, emerald, 3)),
                step(2, BuildStepKind.CONFIGURE, cells(2, 1, "gC"), Set.of(), Map.of())));
        Map<ItemKey, Integer> req = new LinkedHashMap<>();
        req.put(IRON, 6); req.put(emerald, 5); req.put(diamond, 2);
        Map<ItemKey, Integer> avail = new LinkedHashMap<>();
        avail.put(IRON, 1); avail.put(emerald, 0); avail.put(diamond, 1);
        ProjectionModel model = model(plan, 0, 8L, placeable(plan, ProjectionStatus.MISSING_MATERIAL),
                req, avail, false, true);
        WorkOrderRequest request = request(plan, model);
        MaterialGapPlan gapPlan = new MaterialGapPlanner().compute(request, new StageSplitter().split(request));
        assertEquals(3, gapPlan.productionNeeds().size());
        assertEquals(gapPlan.gaps().size(), gapPlan.productionNeeds().size());
        List<String> order = gapPlan.productionNeeds().stream().map(n -> n.key().canonical()).toList();
        List<String> sorted = new ArrayList<>(order);
        Collections.sort(sorted);
        assertEquals(sorted, order, "needs are sorted by canonical ItemKey");
        for (ProductionNeed need : gapPlan.productionNeeds()) {
            assertEquals(need.key(), need.goal().key());
            assertEquals(need.amount(), need.goal().amount());
            assertEquals(model.missing().get(need.key()), need.amount());
            assertTrue(need.amount() > 0);
            assertFalse(need.stageIndexes().isEmpty());
            assertThrows(UnsupportedOperationException.class, () -> need.stageIndexes().clear());
        }
        ProductionNeed iron = gapPlan.productionNeeds().stream().filter(n -> n.key().equals(IRON)).findFirst().orElseThrow();
        assertEquals(5, iron.amount());
        assertEquals(new Goal(IRON, 5), iron.goal());
        assertEquals(List.of(0, 2), iron.stageIndexes());
        ProductionNeed gem = gapPlan.productionNeeds().stream().filter(n -> n.key().equals(emerald)).findFirst().orElseThrow();
        assertEquals(5, gem.amount());
        assertEquals(List.of(2), gem.stageIndexes());
        ProductionNeed hard = gapPlan.productionNeeds().stream().filter(n -> n.key().equals(diamond)).findFirst().orElseThrow();
        assertEquals(1, hard.amount());
        assertEquals(List.of(0), hard.stageIndexes());
    }

    @Test
    void needRecordsAreImmutableCanonicalAndDoNotMutateInputs() {
        Goal goal = new Goal(IRON, 3);
        ProductionNeed need = new ProductionNeed(IRON, 3, goal, List.of(3, 1, 3));
        assertEquals(IRON, need.key());
        assertEquals(3, need.amount());
        assertEquals(goal, need.goal());
        assertEquals(List.of(1, 3), need.stageIndexes());
        assertThrows(UnsupportedOperationException.class, () -> need.stageIndexes().clear());
        assertThrows(IllegalArgumentException.class, () -> new ProductionNeed(IRON, 3, goal, List.of(-1)));
        assertThrows(IllegalArgumentException.class, () -> new ProductionNeed(IRON, 3, new Goal(GOLD, 3), List.of()));
        assertThrows(NullPointerException.class, () -> new ProductionNeed(null, 3, goal, List.of()));
        assertThrows(NullPointerException.class, () -> new ProductionNeed(IRON, 3, null, List.of()));
    }

    @Test
    void workOrderPlannerUsesProjectionValuesDirectlyWithoutStockOrReservationSideEffects() {
        BuildPlan plan = plan("p-order-needs", 0, 2L, List.of(
                step(0, BuildStepKind.PLACE, cells(0, 1, "gA"), Set.of(), Map.of(IRON, 9))));
        ProjectionModel model = model(plan, 0, 2L, placeable(plan, ProjectionStatus.MISSING_MATERIAL),
                Map.of(IRON, 9), Map.of(IRON, 4), false, true);
        WorkOrderRequest request = request(plan, model);
        WorkOrder order = new WorkOrderPlanner().plan("order-needs", new com.gtnhrts.rts.api.core.TaskId(new UUID(0, 20)), request);
        assertEquals(Map.of(IRON, 9), order.required());
        assertEquals(Map.of(IRON, 4), order.available());
        assertEquals(Map.of(IRON, 5), order.missing());
        assertEquals(1, order.productionNeeds().size());
        assertEquals(5, order.productionNeeds().get(0).amount());
        assertEquals(new Goal(IRON, 5), order.productionNeeds().get(0).goal());
        assertEquals(List.of(IRON), order.gaps().stream().map(MaterialGap::key).toList());
        assertEquals(model.required(), order.required());
        assertEquals(model.available(), order.available());
        assertThrows(UnsupportedOperationException.class, () -> order.required().clear());
        assertThrows(UnsupportedOperationException.class, () -> order.productionNeeds().clear());
        assertThrows(UnsupportedOperationException.class, () -> order.issues().clear());
    }
}
