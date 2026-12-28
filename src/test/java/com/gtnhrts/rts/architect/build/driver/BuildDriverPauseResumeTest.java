package com.gtnhrts.rts.architect.build.driver;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildDriverPauseResumeTest {
    private static BuildDriverEngine engine(FakeOrders orders, FakePlanSource plans, FakeWorld world) {
        return new BuildDriverEngine(orders, plans, world, new FakeFormation(), BuildDriverDiagnostics.noop());
    }
    private static void fill(FakeWorld world, BuildPlan plan) {
        for (BuildStep step : plan.steps()) for (PlacementCell cell : step.cells())
            world.blocks.put(cell.target(), new BlockIdentity(cell.expectedBlockId(), cell.expectedMeta(), null));
    }
    private static InstructionResult completed(FakeContext ctx) {
        Instruction i = ctx.requested.get(ctx.requested.size() - 1);
        return InstructionResult.terminal(i.id(), InstructionStatus.COMPLETED, "",
                "rts.architect.build.driver.test.completed", i.args(), ctx.tick);
    }

    @Test
    void pauseStopsNewDispatchAndResumeReevaluatesThenContinues() {
        BuildPlan plan = P090Fixtures.plan("p-pause", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())));
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-pause", plan, model);
        FakeOrders orders = new FakeOrders(order, model);
        FakePlanSource plans = new FakePlanSource(plan);
        FakeWorld world = new FakeWorld(); fill(world, plan);
        BuildDriverEngine engine = engine(orders, plans, world);
        FakeContext ctx = new FakeContext("o-pause");
        engine.onStart(ctx);
        engine.onPause(ctx);
        ctx.tick = 1L; engine.onTick(ctx);
        assertTrue(ctx.requested.isEmpty(), "paused driver must not dispatch");
        engine.onResume(ctx);
        ctx.tick = 1L; engine.onTick(ctx);
        assertEquals(1, ctx.requested.size());
        engine.onInstructionResult(ctx, completed(ctx));
        assertTrue(ctx.complete);
        assertNull(ctx.failure);
    }

    @Test
    void pauseWithInFlightDoesNotReplayAndResumeKeepsSingleInstruction() {
        BuildPlan plan = P090Fixtures.plan("p-pause-flight", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())));
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-pause-flight", plan, model);
        FakeOrders orders = new FakeOrders(order, model);
        FakePlanSource plans = new FakePlanSource(plan);
        FakeWorld world = new FakeWorld(); fill(world, plan);
        BuildDriverEngine engine = engine(orders, plans, world);
        FakeContext ctx = new FakeContext("o-pause-flight");
        engine.onStart(ctx);
        ctx.tick = 1L; engine.onTick(ctx);
        assertEquals(1, ctx.requested.size());
        engine.onPause(ctx);
        ctx.tick = 2L; engine.onTick(ctx);
        engine.onResume(ctx);
        ctx.tick = 2L; engine.onTick(ctx);
        assertEquals(1, ctx.requested.size(), "in-flight instruction is not replayed after resume");
        engine.onInstructionResult(ctx, completed(ctx));
        assertTrue(ctx.complete);
    }

    @Test
    void cancelStopsNewActionsReleasesClaimsAndNeverCompletes() {
        BuildPlan plan = P090Fixtures.plan("p-cancel", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())));
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-cancel", plan, model);
        FakeOrders orders = new FakeOrders(order, model);
        FakePlanSource plans = new FakePlanSource(plan);
        FakeWorld world = new FakeWorld(); fill(world, plan);
        BuildDriverEngine engine = engine(orders, plans, world);
        FakeContext ctx = new FakeContext("o-cancel");
        engine.onStart(ctx);
        engine.onCancel(ctx);
        assertEquals(1, orders.releaseCalls);
        assertEquals(BuildStageMachine.State.CANCELLED, engine.state(ctx.id).orElseThrow().machine.state());
        ctx.tick = 1L; engine.onTick(ctx);
        assertTrue(ctx.requested.isEmpty());
        assertFalse(ctx.complete);
        assertNull(ctx.failure);
    }

    @Test
    void resumeWithChangedWorldRevisionReplansOldPlanInsteadOfFailing() {
        BuildPlan oldPlan = P090Fixtures.plan("p-resume-old", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())), 7L);
        ProjectionModel oldModel = P090Fixtures.model(oldPlan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder oldOrder = P090Fixtures.order("o-resume-change", oldPlan, oldModel);
        BuildPlan newPlan = P090Fixtures.plan("p-resume-new", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())), 8L);
        ProjectionModel newModel = P090Fixtures.model(newPlan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder newOrder = P090Fixtures.order("o-resume-change", newPlan, newModel);
        FakeOrders orders = new FakeOrders(oldOrder, oldModel);
        orders.replanned = newOrder;
        orders.replannedModel = newModel;
        FakePlanSource plans = new FakePlanSource(oldPlan);
        FakeWorld world = new FakeWorld();
        BuildDriverEngine engine = engine(orders, plans, world);
        FakeContext ctx = new FakeContext("o-resume-change");
        engine.onStart(ctx);
        engine.onPause(ctx);
        world.revision = 8L;
        plans.plan = newPlan;
        plans.site = P090Fixtures.site(newPlan);
        engine.onResume(ctx);
        assertEquals(1, orders.replanCalls);
        assertEquals("p-resume-new", engine.state(ctx.id).orElseThrow().order.planId());
        assertNull(ctx.failure);
        ctx.tick = 1L; engine.onTick(ctx);
        assertEquals(1, ctx.requested.size());
        assertEquals("p-resume-new", ctx.requested.get(0).args().get("planId"));
    }
}
