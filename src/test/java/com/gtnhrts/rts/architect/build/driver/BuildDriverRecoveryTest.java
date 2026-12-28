package com.gtnhrts.rts.architect.build.driver;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildDriverRecoveryTest {
    private static BuildDriverEngine engine(FakeOrders orders, FakePlanSource plans, FakeWorld world) {
        return new BuildDriverEngine(orders, plans, world, new FakeFormation(), BuildDriverDiagnostics.noop());
    }

    @Test
    void recoverIsReadOnlyReportsUncertainStepAndNeverDispatches() {
        BuildPlan plan = P090Fixtures.plan("p-recover", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())));
        ProjectionModel model = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        WorkOrder order = P090Fixtures.order("o-recover", plan, model);
        FakeOrders orders = new FakeOrders(order, model);
        FakePlanSource plans = new FakePlanSource(plan);
        FakeWorld world = new FakeWorld();
        BuildDriverEngine engine = engine(orders, plans, world);
        FakeContext ctx = new FakeContext("o-recover");
        engine.onStart(ctx);
        ctx.tick = 1L; engine.onTick(ctx);
        assertEquals(1, ctx.requested.size());
        engine.onRecover(ctx, new RecoveryReport(1L, List.of(), List.of(), List.of(), List.of()));
        BuildRecoveryReport report = engine.lastRecoveryReport(ctx.id).orElseThrow();
        assertEquals("o-recover", report.orderId());
        assertEquals(0, report.confirmedCells());
        assertEquals(1, report.remainingCells());
        assertEquals(List.of(0), report.uncertainSteps());
        assertFalse(report.stale());
        assertEquals(1, ctx.requested.size(), "recovery never submits instructions");
        assertFalse(ctx.complete);
        assertNull(ctx.failure);
    }

    @Test
    void staleOrderFails035AtStartWithoutInstruction() {
        BuildPlan plan = P090Fixtures.plan("p-stale", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 1, Set.of(), Map.of())));
        ProjectionModel base = P090Fixtures.model(plan, ProjectionStatus.PLACEABLE, Map.of(), Map.of(), true);
        ProjectionModel staleModel = new ProjectionModel(base.planId(), base.planHash(), base.worldRevision(),
                base.dimension(), base.cells(), base.required(), base.available(), base.missing(), base.blocked(),
                true, base.materialKnown(), base.issues(),
                ProjectionSummary.of(base.cells().values(), true, base.materialKnown()), base.modelHash());
        WorkOrder staleOrder = P090Fixtures.order("o-stale", plan, staleModel);
        assertTrue(staleOrder.stale());
        FakeOrders orders = new FakeOrders(staleOrder, staleModel);
        BuildDriverEngine engine = engine(orders, new FakePlanSource(plan), new FakeWorld());
        FakeContext ctx = new FakeContext("o-stale");
        engine.onStart(ctx);
        assertNotNull(ctx.failure);
        assertEquals("RTS-BLD-035", ctx.failure.code());
        assertTrue(ctx.requested.isEmpty());
        assertFalse(ctx.complete);
    }

    @Test
    void instructionArgsRoundTripDigestAndRejectExtraKeys() throws Exception {
        BuildPlan plan = P090Fixtures.plan("p-args", List.of(
                P090Fixtures.step(0, BuildStepKind.PLACE, 2, Set.of(), Map.of())));
        BuildStep step = plan.steps().get(0);
        String digest = BuildInstructionArgs.cellsDigest(step);
        assertTrue(digest.matches("[0-9a-f]{64}"));
        BuildInstructionArgs args = new BuildInstructionArgs("o-args", plan.planId(), plan.planHash(), 0, 0,
                "PLACE", plan.worldRevision(), digest);
        Map<String, String> encoded = args.toMap();
        assertEquals(args, BuildInstructionArgs.parse(encoded));
        assertEquals(8, encoded.size());
        assertEquals(encoded, BuildInstructionArgs.class.getMethod("asMap").invoke(args));
        Map<String, String> extra = new LinkedHashMap<>(encoded);
        extra.put("extra", "x");
        assertThrows(IllegalArgumentException.class, () -> BuildInstructionArgs.parse(extra));
        Map<String, String> missing = new LinkedHashMap<>(encoded);
        missing.remove("cellsDigest");
        assertThrows(IllegalArgumentException.class, () -> BuildInstructionArgs.parse(missing));
        assertThrows(IllegalArgumentException.class, () -> BuildInstructionKinds.of(BuildStepKind.VERIFY));
        assertEquals(BuildInstructionKinds.WIRE, BuildInstructionKinds.of(BuildStepKind.WIRE));
    }
}
