package com.gtnhrts.rts.test.archcore.build.plan;

import static com.gtnhrts.rts.test.archcore.build.plan.StageSplitTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Pivot;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.BuildStepKind;
import com.gtnhrts.rts.api.build.ProjectionStatus;
import com.gtnhrts.rts.api.build.StructurePart;
import com.gtnhrts.rts.api.build.StructureSpec;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.build.plan.*;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.*;
import org.junit.jupiter.api.Test;

final class WorkOrderDeterminismTest {
    private static StructureSpec structure(String id) {
        return new StructureSpec(id, "structure " + id, new GridPos(1, 1, 1),
                Map.of(new GridPos(0, 0, 0), new StructurePart(StructureRole.CASING, true, Set.of("test:block"))),
                Optional.empty(), new Pivot(new GridPos(0, 0, 0)), false, Set.of("mod:a", "mod:b"));
    }

    private static BuildPlan twoStepPlan(String id, String path) {
        return StageSplitTest.plan(id, 0, 11L, List.of(
                step(0, BuildStepKind.PLACE, cells(0, 1, "gA"), Set.of(), Map.of(IRON, 3)),
                step(1, BuildStepKind.PLACE, cells(1, 1, "g" + path), Set.of(0), Map.of(IRON, 2))));
    }

    private static WorkOrderRequest request(BuildPlan plan, List<StructureSpec> structures, long tick) {
        ProjectionModel model = model(plan, 0, 11L, placeable(plan, ProjectionStatus.PLACEABLE),
                Map.of(IRON, 5), Map.of(IRON, 2), false, true);
        return new WorkOrderRequest(plan, site(plan), model, StagePolicy.defaults(), structures, tick);
    }

    private static WorkOrder order(String orderId, TaskId taskId, BuildPlan plan, List<StructureSpec> structures,
            long tick) {
        return new WorkOrderPlanner().plan(orderId, taskId, request(plan, structures, tick));
    }

    @Test
    void sameInputSameStageSequenceAndOrderHash() {
        BuildPlan plan = twoStepPlan("p-hash", "A");
        List<StructureSpec> structures = List.of(structure("s1"), structure("s2"));
        TaskId task1 = new TaskId(new UUID(0, 1)), task2 = new TaskId(new UUID(0, 2));
        WorkOrder first = order("order-a", task1, plan, structures, 100L);
        WorkOrder second = order("order-b", task2, plan, structures, 200L);
        assertEquals(first.orderHash(), second.orderHash());
        assertEquals(64, first.orderHash().length());
        assertTrue(first.orderHash().matches("[0-9a-f]{64}"));
        assertEquals(first.orderHash(), WorkOrderHash.orderHash(first));
        assertEquals(first.stages(), second.stages());
        assertEquals(first.stages().stream().map(BuildStage::stageId).toList(),
                second.stages().stream().map(BuildStage::stageId).toList());
        assertEquals(List.of(StageKind.DEPENDENCY, StageKind.DEPENDENCY), first.stages().stream().map(BuildStage::kind).toList());
        assertEquals(List.of(0), first.stages().get(0).stepIndexes());
        assertEquals(List.of(1), first.stages().get(1).stepIndexes());
        assertEquals(Set.of(0), first.stages().get(1).dependsOn());
        assertNotEquals("order-a", second.orderId());
        assertNotEquals(task1, second.taskId());
        assertNotEquals(first.observedAtTick(), second.observedAtTick());
        assertEquals(first.planId(), second.planId());
        assertEquals(first.planHash(), second.planHash());
        assertThrows(UnsupportedOperationException.class, () -> first.stages().clear());
        assertThrows(UnsupportedOperationException.class, () -> first.deferredSteps().clear());
        assertThrows(UnsupportedOperationException.class, () -> first.structures().clear());
    }

    @Test
    void orderHashBindsPlanStagesMaterialNeedsAndStructures() {
        BuildPlan basePlan = twoStepPlan("p-base", "A");
        List<StructureSpec> structures = List.of(structure("s1"));
        WorkOrder base = order("order-base", new TaskId(new UUID(0, 50)), basePlan, structures, 10L);
        WorkOrder differentPlan = order("order-base", new TaskId(new UUID(0, 50)),
                twoStepPlan("p-other", "A"), structures, 10L);
        assertNotEquals(base.orderHash(), differentPlan.orderHash());
        BuildPlan differentRegion = twoStepPlan("p-base", "B");
        WorkOrder regionChanged = order("order-base", new TaskId(new UUID(0, 50)), differentRegion, structures, 10L);
        assertNotEquals(base.stages(), regionChanged.stages());
        assertNotEquals(base.orderHash(), regionChanged.orderHash());
        WorkOrder changedStructures = order("order-base", new TaskId(new UUID(0, 50)), basePlan,
                List.of(structure("s2")), 10L);
        assertNotEquals(base.orderHash(), changedStructures.orderHash());
        List<StructureSpec> noStructures = List.of();
        assertNotEquals(base.orderHash(), order("order-base", new TaskId(new UUID(0, 50)), basePlan,
                noStructures, 10L).orderHash());

        ProjectionModel differentMaterial = model(basePlan, 0, 11L, placeable(basePlan, ProjectionStatus.PLACEABLE),
                Map.of(IRON, 5), Map.of(IRON, 4), false, true);
        WorkOrder materialChanged = new WorkOrderPlanner().plan("order-base", new TaskId(new UUID(0, 50)),
                new WorkOrderRequest(basePlan, site(basePlan), differentMaterial, StagePolicy.defaults(), structures, 10L));
        assertNotEquals(base.orderHash(), materialChanged.orderHash());
        assertEquals(base.productionNeeds().size(), materialChanged.productionNeeds().size());
        assertNotEquals(base.productionNeeds().get(0).amount(), materialChanged.productionNeeds().get(0).amount());
    }

    @Test
    void orderHashChangesWithOrderIdentityOrStructuresButNeverTaskOrderOrTick() {
        BuildPlan plan = twoStepPlan("p-identity", "A");
        List<StructureSpec> structures = List.of(structure("s1"));
        WorkOrder first = order("order-one", new TaskId(new UUID(0, 77)), plan, structures, 1L);
        WorkOrder sameValues = order("order-two", new TaskId(new UUID(0, 88)), plan, structures, 999L);
        assertEquals(first.orderHash(), sameValues.orderHash());
        assertEquals(WorkOrderHash.orderHash(first), WorkOrderHash.orderHash(sameValues));
        WorkOrder differentBlueprintToken = new WorkOrderPlanner().plan("order-one", new TaskId(new UUID(0, 77)),
                new WorkOrderRequest(new BuildPlan(plan.planId(), "other-source", plan.dimension(), plan.anchorCell(),
                        plan.pivot(), plan.transform(), plan.array(), plan.steps(), plan.materialCost(), plan.issues(),
                        plan.planHash(), plan.worldRevision()), site(plan),
                        model(plan, 0, 11L, placeable(plan, ProjectionStatus.PLACEABLE), Map.of(IRON, 5),
                                Map.of(IRON, 2), false, true), StagePolicy.defaults(), structures, 1L));
        assertNotEquals(first.orderHash(), differentBlueprintToken.orderHash());
    }

    @Test
    void orderRecordsAreImmutableAndRejectInvalidHashesOrCounts() {
        WorkOrder order = order("order-immutable", new TaskId(new UUID(0, 9)), twoStepPlan("p-immutable", "A"), List.of(), 5L);
        assertTrue(order.orderHash().matches("[0-9a-f]{64}"));
        assertThrows(UnsupportedOperationException.class, () -> order.stages().clear());
        assertThrows(UnsupportedOperationException.class, () -> order.required().clear());
        assertThrows(UnsupportedOperationException.class, () -> order.gaps().clear());
        assertThrows(UnsupportedOperationException.class, () -> order.productionNeeds().clear());
        assertThrows(UnsupportedOperationException.class, () -> order.issues().clear());
        assertThrows(UnsupportedOperationException.class, () -> order.structures().clear());
        assertThrows(IllegalArgumentException.class, () -> new BuildStage(0, "", StageKind.DEPENDENCY, List.of(0),
                Set.of(), 1, 0, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new BuildStage(1, "s1", StageKind.PHASE, List.of(0),
                Set.of(1), 1, 0, Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new WorkOrderIssue("BAD", -1, Optional.empty(), "x"));
    }
}
