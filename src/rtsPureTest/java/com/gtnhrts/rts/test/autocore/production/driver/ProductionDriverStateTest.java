package com.gtnhrts.rts.test.autocore.production.driver;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.autocore.production.driver.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProductionDriverStateTest {
    static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    static ProductionOrder order(OrderState state) {
        return new ProductionOrder("order-1", "task-1", "entry-1", ScopeId.solo("solo"), STONE.canonical(), 5, 1, state, 7, "baseline-1", 0L);
    }
    static PlanStage planStage(Set<StageFlag> flags, int batches) {
        return new PlanStage(0, "stage-0", new RecipeId("minecraft:stone"), batches, Map.of(STONE, 2),
                Map.of(STONE, 2), Map.of(), List.of(), 0, Optional.empty(), Set.of(), flags);
    }
    static Plan plan(PlanId id, long generation, List<PlanStage> stages) {
        return new Plan(id, generation, generation + 1, PlanStatus.READY, new Goal(STONE, 5), "input", "policy", "hash-" + generation,
                null, stages, List.of(), Map.of(), List.of(), List.of(), 0, 0);
    }
    static StageRun stage(int idx, StageState state) {
        return new StageRun(idx, "stage-" + idx, 7, state, Optional.empty(), Optional.empty(), Optional.empty(), List.of(), 0);
    }
    static Receipt receipt(String id, ReceiptKind kind, ReceiptStatus status, int observed) {
        return new Receipt(id, kind, STONE.canonical(), observed, observed, status, "test-ref", 1L, "{}");
    }
    @Test void readyPlanStagesPreserveIndexAndBecomePending() {
        StageSequencer seq = new StageSequencer(); Plan p = plan(new PlanId("plan-1"), 7, List.of(planStage(Set.of(), 2)));
        List<StageRun> stages = seq.planStages(p, OrderState.READY);
        assertEquals(1, stages.size()); assertEquals(StageState.PENDING, stages.get(0).state()); assertEquals(7, stages.get(0).planGeneration());
        assertThrows(IllegalArgumentException.class, () -> seq.planStages(new Plan(new PlanId("x"), 1, 1, PlanStatus.STALE, new Goal(STONE, 1), "i", "p", "h", null, List.of(), List.of(), Map.of(), List.of(), List.of(), 0, 0), OrderState.PLANNING));
    }
    @Test void driverStateTracksActiveStageAndAllDoneWithoutMutation() {
        DriverState state = new DriverState(order(OrderState.RUNNING), "plan-1", "hash", List.of(stage(0, StageState.LOADING), stage(1, StageState.PENDING)), false, 3L);
        assertEquals(0, state.activeStage().orElseThrow().stageIndex()); assertFalse(state.allStagesDone());
        DriverState done = state.withStages(List.of(stage(0, StageState.DONE)), 4L);
        assertTrue(done.allStagesDone()); assertEquals(4L, done.lastProgressTick()); assertEquals(StageState.LOADING, state.stages().get(0).state());
        assertThrows(IllegalArgumentException.class, () -> new DriverState(order(OrderState.RUNNING), "", "", List.of(stage(1, StageState.PENDING)), false, 0));
    }
    @Test void collectionRequiresCompleteConfirmedReceiptsAndExplicitReleaseGate() {
        CollectionCoordinator c = new CollectionCoordinator();
        Receipt ok = receipt("r1", ReceiptKind.COLLECT, ReceiptStatus.CONFIRMED, 3);
        CollectionCoordinator.Decision good = c.evaluate(new CollectionResult(true, List.of(ok), ""), 3);
        assertTrue(good.complete()); assertTrue(good.releaseAllowed()); assertFalse(good.needsAttention()); assertEquals(3, good.confirmedDelta()); assertEquals("", good.code());
        CollectionCoordinator.Decision unconfirmed = c.evaluate(new CollectionResult(true, List.of(receipt("r2", ReceiptKind.COLLECT, ReceiptStatus.UNCONFIRMED, 3)), "RTS-EXEC-009"), 3);
        assertFalse(unconfirmed.complete()); assertTrue(unconfirmed.needsAttention()); assertFalse(unconfirmed.releaseAllowed()); assertTrue(unconfirmed.code().startsWith("RTS-"));
        assertFalse(c.evaluate(new CollectionResult(true, List.of(ok), "RTS-EXEC-013"), 3).releaseAllowed());
        assertFalse(c.evaluate(new CollectionResult(false, List.of(ok), ""), 3).complete());
        assertTrue(c.evaluate(new CollectionResult(true, List.of(), ""), 0).needsAttention(), "empty complete result is never accepted");
        CollectionCoordinator.Decision partial = c.evaluate(new CollectionResult(true, List.of(ok), ""), 5);
        assertFalse(partial.complete()); assertEquals("RTS-EXEC-011", partial.code()); assertEquals(3, partial.confirmedDelta());
    }
    @Test void receiptStatusesUnconfirmedAndStaleNeverCountAsConfirmedProduction() {
        CollectionCoordinator c = new CollectionCoordinator();
        Receipt partial = receipt("p", ReceiptKind.COLLECT, ReceiptStatus.PARTIAL, 2);
        Receipt stale = receipt("s", ReceiptKind.COLLECT, ReceiptStatus.STALE, 9);
        CollectionResult result = new CollectionResult(true, List.of(partial, stale), "");
        CollectionCoordinator.Decision d = c.evaluate(result, 0);
        assertFalse(d.complete()); assertTrue(d.needsAttention()); assertEquals(2, d.confirmedDelta(), "partial counts observed only; stale 9 must not add");
        Receipt failed = receipt("f", ReceiptKind.COLLECT, ReceiptStatus.FAILED, 4);
        assertTrue(c.evaluate(new CollectionResult(true, List.of(ok(1), failed), ""), 0).needsAttention());
    }
    private static Receipt ok(int n) { return receipt("ok" + n, ReceiptKind.COLLECT, ReceiptStatus.CONFIRMED, n); }
}
