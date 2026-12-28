package com.gtnhrts.rts.architect.build.driver;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildDriverPartialTest {
    private static void fill(FakeWorld world, BuildPlan plan) {
        for (BuildStep step : plan.steps()) for (PlacementCell cell : step.cells())
            world.blocks.put(cell.target(), new BlockIdentity(cell.expectedBlockId(), cell.expectedMeta(), null));
    }

    @Test
    void partialCountsConfirmedCellsReplansAndDispatchesOnlyNewPlan() {
        BuildPlan oldPlan = P090Fixtures.plan("p-partial-old", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 2, Set.of(), Map.of())));
        ProjectionModel oldModel = P090Fixtures.model(oldPlan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder oldOrder = P090Fixtures.order("o-partial", oldPlan, oldModel);
        BuildPlan newPlan = P090Fixtures.plan("p-partial-new", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())));
        ProjectionModel newModel = P090Fixtures.model(newPlan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder newOrder = P090Fixtures.order("o-partial", newPlan, newModel);
        FakeOrders orders = new FakeOrders(oldOrder, oldModel);
        orders.replanned = newOrder;
        orders.replannedModel = newModel;
        FakePlanSource plans = new FakePlanSource(oldPlan);
        FakeWorld world = new FakeWorld();
        PlacementCell firstConfirmed = oldPlan.steps().get(0).cells().get(0);
        world.blocks.put(firstConfirmed.target(), new BlockIdentity(firstConfirmed.expectedBlockId(),
                firstConfirmed.expectedMeta(), null));
        BuildDriverEngine engine = new BuildDriverEngine(orders, plans, world, new FakeFormation(),
                BuildDriverDiagnostics.noop());
        FakeContext ctx = new FakeContext("o-partial");
        engine.onStart(ctx);
        ctx.tick = 1L; engine.onTick(ctx);
        assertEquals(1, ctx.requested.size());
        Instruction first = ctx.requested.get(0);
        Map<String, String> evidence = new LinkedHashMap<>(first.args());
        evidence.put("confirmedCells", "1");
        engine.onInstructionResult(ctx, InstructionResult.terminal(first.id(), InstructionStatus.PARTIAL, "",
                "rts.architect.build.driver.test.partial", evidence, ctx.tick));
        assertEquals(1, orders.replanCalls);
        assertEquals("p-partial-new", engine.state(ctx.id).orElseThrow().order.planId());
        assertEquals(1, engine.state(ctx.id).orElseThrow().verifiedCells);
        assertFalse(ctx.complete);
        plans.plan = newPlan;
        plans.site = P090Fixtures.site(newPlan);
        ctx.tick = 2L; engine.onTick(ctx);
        assertEquals(2, ctx.requested.size());
        assertEquals("p-partial-new", ctx.requested.get(1).args().get("planId"));
        Instruction second = ctx.requested.get(1);
        engine.onInstructionResult(ctx, InstructionResult.terminal(second.id(), InstructionStatus.COMPLETED, "",
                "rts.architect.build.driver.test.completed", second.args(), ctx.tick));
        assertTrue(ctx.complete);
        assertNull(ctx.failure);
    }

    @Test
    void failedInstructionRetriesTwiceWithBackoffThenExhausts034() {
        BuildPlan plan = P090Fixtures.plan("p-retry", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())));
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-retry", plan, model);
        FakeOrders orders = new FakeOrders(order, model);
        FakePlanSource plans = new FakePlanSource(plan);
        FakeWorld world = new FakeWorld(); fill(world, plan);
        BuildDriverEngine engine = new BuildDriverEngine(orders, plans, world, new FakeFormation(),
                BuildDriverDiagnostics.noop());
        FakeContext ctx = new FakeContext("o-retry");
        engine.onStart(ctx);
        ctx.tick = 1L; engine.onTick(ctx);
        for (int attempt = 0; attempt < 3; attempt++) {
            Instruction i = ctx.requested.get(ctx.requested.size() - 1);
            engine.onInstructionResult(ctx, InstructionResult.terminal(i.id(), InstructionStatus.FAILED,
                    "RTS-BLD-032", "rts.architect.build.driver.test.failed", i.args(), ctx.tick));
            if (attempt < 2) {
                assertNull(ctx.failure);
                ctx.tick += 20L; engine.onTick(ctx);
                assertEquals(attempt + 2, ctx.requested.size());
            }
        }
        assertNotNull(ctx.failure);
        assertEquals("RTS-BLD-034", ctx.failure.code());
        assertFalse(ctx.complete);
    }

    @Test
    void onTickRevisionChangeReplansInsteadOfFailingOrReplaying() {
        BuildPlan oldPlan = P090Fixtures.plan("p-rev-old", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())), 7L);
        ProjectionModel oldModel = P090Fixtures.model(oldPlan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder oldOrder = P090Fixtures.order("o-rev-change", oldPlan, oldModel);
        BuildPlan newPlan = P090Fixtures.plan("p-rev-new", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())), 8L);
        ProjectionModel newModel = P090Fixtures.model(newPlan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder newOrder = P090Fixtures.order("o-rev-change", newPlan, newModel);
        FakeOrders orders = new FakeOrders(oldOrder, oldModel);
        orders.replanned = newOrder;
        orders.replannedModel = newModel;
        FakePlanSource plans = new FakePlanSource(oldPlan);
        FakeWorld world = new FakeWorld();
        BuildDriverEngine engine = new BuildDriverEngine(orders, plans, world, new FakeFormation(),
                BuildDriverDiagnostics.noop());
        FakeContext ctx = new FakeContext("o-rev-change");
        engine.onStart(ctx);
        world.revision = 8L;
        plans.plan = newPlan;
        plans.site = P090Fixtures.site(newPlan);
        ctx.tick = 1L; engine.onTick(ctx);
        assertEquals(1, orders.replanCalls);
        assertNull(ctx.failure);
        assertEquals(1, ctx.requested.size());
        assertEquals("p-rev-new", ctx.requested.get(0).args().get("planId"));
        assertEquals("o-rev-change", engine.state(ctx.id).orElseThrow().order.orderId());
    }
}
