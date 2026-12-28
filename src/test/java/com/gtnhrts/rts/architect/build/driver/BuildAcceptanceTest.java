package com.gtnhrts.rts.architect.build.driver;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Pivot;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildAcceptanceTest {
    private static StructureSpec structure() {
        return new StructureSpec("s1", "test", new GridPos(1, 1, 1), Map.of(), Optional.empty(),
                new Pivot(new GridPos(0, 0, 0)), false, Set.of());
    }
    private static BuildPlan one(BuildStepKind kind) {
        return P090Fixtures.plan("p-accept-" + kind.name(), List.of(
                P090Fixtures.step(0, kind, 1, Set.of(), Map.of())));
    }
    private static BuildDriverEngine engine(FakeOrders orders, FakePlanSource plans, FakeWorld world,
            FakeFormation formation) {
        return new BuildDriverEngine(orders, plans, world, formation, BuildDriverDiagnostics.noop());
    }

    @Test
    void completedReceiptWithoutMatchingWorldReadbackNeverAdvances() {
        BuildPlan plan = one(BuildStepKind.PLACE);
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-accept", plan, model);
        FakeOrders orders = new FakeOrders(order, model);
        FakePlanSource plans = new FakePlanSource(plan);
        FakeWorld world = new FakeWorld(); // target remains air: receipt alone is not acceptance
        FakeFormation formation = new FakeFormation();
        BuildDriverEngine engine = engine(orders, plans, world, formation);
        FakeContext ctx = new FakeContext("o-accept");
        engine.onStart(ctx);
        ctx.tick = 1L; engine.onTick(ctx);
        Instruction i = ctx.requested.get(0);
        engine.onInstructionResult(ctx, InstructionResult.terminal(i.id(), InstructionStatus.COMPLETED, "",
                "rts.architect.build.driver.test.completed", i.args(), ctx.tick));
        assertFalse(ctx.complete);
        assertNotNull(ctx.failure);
        assertEquals("RTS-BLD-032", ctx.failure.code());
        assertEquals(0, formation.calls);
    }

    @Test
    void wireAcceptanceRecordsUnverifiedLoadAndFormationMustBeFormed() {
        BuildPlan plan = one(BuildStepKind.WIRE);
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-wire", plan, model, List.of(structure()));
        BuildStep step = plan.steps().get(0);
        FakeWorld world = new FakeWorld();
        world.cables.put(step.cells().get(0).target(), "wire-1");
        world.connections.put(step.cells().get(0).target(), 2);
        BuildAcceptanceGate gate = new BuildAcceptanceGate();
        BuildAcceptanceResult wire = gate.verifyStep(order, order.stages().get(0), step, model, world);
        assertTrue(wire.accepted());
        assertTrue(wire.evidence().contains("wire-load-unverified"));
        FakeFormation formation = new FakeFormation();
        formation.state = FormationState.INCOMPLETE;
        BuildAcceptanceResult incomplete = gate.verifyFormation(order, world, formation,
                P090Fixtures.site(plan), 1);
        assertFalse(incomplete.accepted());
        assertEquals("RTS-BLD-012", incomplete.code());
        formation.state = FormationState.UNKNOWN;
        assertEquals("RTS-BLD-014", gate.verifyFormation(order, world, formation,
                P090Fixtures.site(plan), 1).code());
        formation.state = FormationState.FORMED;
        assertTrue(gate.verifyFormation(order, world, formation, P090Fixtures.site(plan), 1).accepted());
    }

    @Test
    void formationIncompleteBlocksCompletionAfterAllSteps() {
        BuildPlan plan = one(BuildStepKind.PLACE);
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-form", plan, model, List.of(structure()));
        FakeOrders orders = new FakeOrders(order, model);
        FakePlanSource plans = new FakePlanSource(plan);
        FakeWorld world = new FakeWorld();
        for (PlacementCell cell : plan.steps().get(0).cells())
            world.blocks.put(cell.target(), new BlockIdentity(cell.expectedBlockId(), cell.expectedMeta(), null));
        FakeFormation formation = new FakeFormation();
        formation.state = FormationState.INCOMPLETE;
        BuildDriverEngine engine = engine(orders, plans, world, formation);
        FakeContext ctx = new FakeContext("o-form");
        engine.onStart(ctx);
        ctx.tick = 1L; engine.onTick(ctx);
        Instruction i = ctx.requested.get(0);
        engine.onInstructionResult(ctx, InstructionResult.terminal(i.id(), InstructionStatus.COMPLETED, "",
                "rts.architect.build.driver.test.completed", i.args(), ctx.tick));
        assertFalse(ctx.complete);
        assertNotNull(ctx.failure);
        assertEquals("RTS-BLD-012", ctx.failure.code());
        assertEquals(1, formation.calls);
    }
}
