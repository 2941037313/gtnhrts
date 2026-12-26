package com.gtnhrts.rts.test.autocore.production.collect;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.MachinePhase;
import com.gtnhrts.rts.api.plan.MachineRun;
import com.gtnhrts.rts.api.plan.OutputDisposition;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.TailingsDisposition;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.autocore.production.collect.CollectionPlan;
import com.gtnhrts.rts.autocore.production.collect.OutputClassifier;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P067 pure release gate boundaries: targets, percent chance, extras, tailings, empty ports, shared, stale. */
final class OutputReleaseGateTest {
    private static final OutputSpec PRIMARY = CollectTestSupport.itemSpec(CollectTestSupport.IRON, 1, 10000,
            OutputRole.PRIMARY);
    private static final OutputSpec EXTRA = CollectTestSupport.itemSpec(CollectTestSupport.SLAG, 1, 10000,
            OutputRole.EXTRA);
    private static final OutputSpec CHANCED = CollectTestSupport.itemSpec(CollectTestSupport.DUST, 1, 2500,
            OutputRole.EXTRA);
    private static final String IRON = OutputClassifier.key(PRIMARY);
    private static final String SLAG = OutputClassifier.key(EXTRA);
    private static final String DUST = OutputClassifier.key(CHANCED);

    private static CollectionPlan plan(List<OutputSpec> specs, Map<String, Integer> expected,
            Map<String, Integer> received, Map<String, Integer> extras) {
        MachineRun run = new MachineRun("run-gate", "station-1", "recipe:gate", 1, MachinePhase.DONE, List.of(),
                new com.gtnhrts.rts.api.plan.OutputOwner("order-1", 0, "claim-output"),
                new LinkedHashMap<>(expected), new LinkedHashMap<>(received), new LinkedHashMap<>(extras), 0L);
        return CollectionPlan.from(run, specs);
    }

    private static ReleaseGate.Input input(CollectionPlan plan, OutputPolicy policy) {
        return new ReleaseGate.Input(plan, policy, true, true, true, true, true, false, true, Set.of(), 0, 0);
    }

    @Test
    void completeOutputsStoppedMachineCleanTailingsEmptyConfirmedPortsAndSharedGroupRelease() {
        CollectionPlan plan = plan(List.of(PRIMARY, EXTRA, CHANCED), Map.of(IRON, 2, SLAG, 1),
                Map.of(IRON, 2, SLAG, 1), Map.of(DUST, 7));
        ReleaseGate.Decision done = ReleaseGate.evaluate(input(plan, ReleaseGate.defaultPolicy()));
        assertTrue(done.canRelease());
        assertEquals("", done.blockerCode());
        assertEquals("RELEASE", done.recoveryAction());
        assertTrue(done.pendingKeys().isEmpty());
        assertEquals(8, done.localTopUpsRemaining());
        assertEquals(10, done.orderReplansRemaining());
        assertEquals(0, done.localTopUpsRemaining() - 8);
        assertThrows(IllegalArgumentException.class, () -> new ReleaseGate.Input(plan, ReleaseGate.defaultPolicy(),
                true, true, true, true, true, false, true, Set.of(), -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ReleaseGate.Decision(true, "RTS-EXEC-011",
                "RELEASE", 0, 0, List.of()));
    }

    @Test
    void probabilityPrimaryAtTwoOfThreeIsNotCompleteAndMovesLocalTopUpThenOrderReplan() {
        OutputSpec chancePrimary = CollectTestSupport.itemSpec(CollectTestSupport.IRON, 1, 8000, OutputRole.PRIMARY);
        assertFalse(chancePrimary.guaranteed());
        CollectionPlan twoOfThree = plan(List.of(chancePrimary), Map.of(IRON, 3), Map.of(IRON, 2), Map.of());
        OutputPolicy defaults = ReleaseGate.defaultPolicy();
        ReleaseGate.Decision local = ReleaseGate.evaluate(input(twoOfThree, defaults));
        assertFalse(local.canRelease());
        assertEquals("RTS-EXEC-009", local.blockerCode());
        assertEquals("LOCAL_TOPUP", local.recoveryAction());
        assertEquals(List.of(IRON), local.pendingKeys());
        assertEquals(8, local.localTopUpsRemaining());
        assertEquals(10, local.orderReplansRemaining());

        ReleaseGate.Decision order = ReleaseGate.evaluate(new ReleaseGate.Input(twoOfThree, defaults, true, true,
                true, true, true, false, true, Set.of(), 8, 0));
        assertFalse(order.canRelease());
        assertEquals("RTS-EXEC-011", order.blockerCode());
        assertEquals("ORDER_REPLAN", order.recoveryAction());
        assertEquals(0, order.localTopUpsRemaining());
        assertEquals(10, order.orderReplansRemaining());

        ReleaseGate.Decision exhausted = ReleaseGate.evaluate(new ReleaseGate.Input(twoOfThree, defaults, true, true,
                true, true, true, false, true, Set.of(), 8, 10));
        assertFalse(exhausted.canRelease());
        assertEquals("RTS-EXEC-011", exhausted.blockerCode());
        assertEquals("BLOCKED", exhausted.recoveryAction());
        assertEquals(0, exhausted.orderReplansRemaining());

        CollectionPlan threeOfThree = plan(List.of(chancePrimary), Map.of(IRON, 3), Map.of(IRON, 3), Map.of());
        assertTrue(ReleaseGate.evaluate(input(threeOfThree, defaults)).canRelease(),
                "probability primary completes only at the projected expected amount");
    }

    @Test
    void receivedAboveExpectedIsStaleAndNeverPartOfAReleasedResult() {
        CollectionPlan over = plan(List.of(PRIMARY), Map.of(IRON, 3), Map.of(IRON, 4), Map.of());
        ReleaseGate.Decision stale = ReleaseGate.evaluate(input(over, ReleaseGate.defaultPolicy()));
        assertFalse(stale.canRelease());
        assertEquals("RTS-EXEC-010", stale.blockerCode());
        assertEquals("STALE", stale.recoveryAction());
    }

    @Test
    void guaranteedExtrasMustBeCollectedAndLeaveExplicitNeedsEvidence() {
        CollectionPlan missingExtra = plan(List.of(PRIMARY, EXTRA, CHANCED), Map.of(IRON, 1, SLAG, 1),
                Map.of(IRON, 1), Map.of());
        ReleaseGate.Decision blocked = ReleaseGate.evaluate(input(missingExtra, ReleaseGate.defaultPolicy()));
        assertFalse(blocked.canRelease());
        assertEquals("RTS-EXEC-011", blocked.blockerCode());
        assertEquals(List.of(SLAG), blocked.pendingKeys());
        assertEquals("LOCAL_TOPUP", blocked.recoveryAction());
        CollectionPlan full = plan(List.of(PRIMARY, EXTRA, CHANCED), Map.of(IRON, 1, SLAG, 1),
                Map.of(IRON, 1, SLAG, 1), Map.of());
        assertTrue(ReleaseGate.evaluate(input(full, ReleaseGate.defaultPolicy())).canRelease(),
                "absent chanced extras are not a threshold under COLLECT_OBSERVED");

        OutputPolicy leaveExtras = new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.LEAVE_EXPLICIT, OutputDisposition.LEAVE_EXPLICIT, TailingsDisposition.RETURN_TO_SOURCE,
                true, 8, 10);
        ReleaseGate.Decision needEvidence = ReleaseGate.evaluate(input(missingExtra, leaveExtras));
        assertFalse(needEvidence.canRelease());
        assertEquals("RTS-EXEC-011", needEvidence.blockerCode());
        assertEquals(Set.of(SLAG, DUST), Set.copyOf(needEvidence.pendingKeys()));
        ReleaseGate.Decision evidenced = ReleaseGate.evaluate(new ReleaseGate.Input(missingExtra, leaveExtras, true,
                true, true, true, true, false, true, Set.of(SLAG, DUST), 0, 0));
        assertTrue(evidenced.canRelease(), "explicit leave evidence resolves only the explicitly left keys");
        ReleaseGate.Decision partialEvidence = ReleaseGate.evaluate(new ReleaseGate.Input(missingExtra, leaveExtras,
                true, true, true, true, true, false, true, Set.of(SLAG), 0, 0));
        assertFalse(partialEvidence.canRelease());
        assertEquals(List.of(DUST), partialEvidence.pendingKeys());

        OutputPolicy leaveMain = new OutputPolicy(OutputDisposition.LEAVE_EXPLICIT,
                OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_OBSERVED,
                TailingsDisposition.RETURN_TO_SOURCE, true, 8, 10);
        CollectionPlan noPrimary = plan(List.of(PRIMARY), Map.of(IRON, 1), Map.of(), Map.of());
        assertFalse(ReleaseGate.evaluate(input(noPrimary, leaveMain)).canRelease());
        assertTrue(ReleaseGate.evaluate(new ReleaseGate.Input(noPrimary, leaveMain, true, true, true, true, true, false,
                true, Set.of(IRON), 0, 0)).canRelease());
    }

    @Test
    void stoppedMachineTailingsAndCatalystAreIndependentReleaseRequirements() {
        CollectionPlan full = plan(List.of(PRIMARY, EXTRA), Map.of(IRON, 1, SLAG, 1), Map.of(IRON, 1, SLAG, 1),
                Map.of());
        OutputPolicy defaults = ReleaseGate.defaultPolicy();
        ReleaseGate.Decision moving = ReleaseGate.evaluate(new ReleaseGate.Input(full, defaults, false, true, true,
                true, true, false, true, Set.of(), 0, 0));
        assertFalse(moving.canRelease());
        assertEquals("RTS-EXEC-011", moving.blockerCode());
        assertEquals("WAIT_STOP", moving.recoveryAction());
        ReleaseGate.Decision tail = ReleaseGate.evaluate(new ReleaseGate.Input(full, defaults, true, false, true,
                true, true, false, true, Set.of(), 0, 0));
        assertFalse(tail.canRelease());
        assertEquals("RTS-EXEC-013", tail.blockerCode());
        assertEquals("TAILINGS", tail.recoveryAction());
        ReleaseGate.Decision catalyst = ReleaseGate.evaluate(new ReleaseGate.Input(full, defaults, true, true, false,
                true, true, false, true, Set.of(), 0, 0));
        assertFalse(catalyst.canRelease());
        assertEquals("RTS-EXEC-013", catalyst.blockerCode());
        assertEquals("TAILINGS", catalyst.recoveryAction());
        assertTrue(ReleaseGate.evaluate(new ReleaseGate.Input(full, defaults, true, true, true, true, true, false,
                true, Set.of(), 0, 0)).canRelease());
    }

    @Test
    void unconfirmedReadbackInventoryBlockResidualPortsAndSharedOwnershipEachBlockRelease() {
        CollectionPlan full = plan(List.of(PRIMARY, EXTRA), Map.of(IRON, 1, SLAG, 1), Map.of(IRON, 1, SLAG, 1),
                Map.of());
        OutputPolicy defaults = ReleaseGate.defaultPolicy();
        ReleaseGate.Decision readback = ReleaseGate.evaluate(new ReleaseGate.Input(full, defaults, true, true, true,
                false, true, false, true, Set.of(), 0, 0));
        assertFalse(readback.canRelease());
        assertEquals("RTS-EXEC-008", readback.blockerCode());
        assertEquals("READBACK", readback.recoveryAction());
        ReleaseGate.Decision inventory = ReleaseGate.evaluate(new ReleaseGate.Input(full, defaults, true, true, true,
                true, true, true, true, Set.of(), 0, 0));
        assertFalse(inventory.canRelease());
        assertEquals("RTS-EXEC-011", inventory.blockerCode());
        assertEquals("INVENTORY", inventory.recoveryAction());
        ReleaseGate.Decision residual = ReleaseGate.evaluate(new ReleaseGate.Input(full, defaults, true, true, true,
                true, false, false, true, Set.of(), 0, 0));
        assertFalse(residual.canRelease());
        assertEquals("RTS-EXEC-013", residual.blockerCode());
        assertEquals("DRAIN_PORTS", residual.recoveryAction());
        ReleaseGate.Decision shared = ReleaseGate.evaluate(new ReleaseGate.Input(full, defaults, true, true, true,
                true, true, false, false, Set.of(), 0, 0));
        assertFalse(shared.canRelease());
        assertEquals("RTS-EXEC-012", shared.blockerCode());
        assertEquals("SHARED_OUTPUT", shared.recoveryAction());
        OutputPolicy noEmptyRequired = new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_OBSERVED,
                TailingsDisposition.RETURN_TO_SOURCE, false, 8, 10);
        assertTrue(ReleaseGate.evaluate(new ReleaseGate.Input(full, noEmptyRequired, true, true, true, true, false,
                false, true, Set.of(), 0, 0)).canRelease(),
                "policy explicitly disabling empty-port requirement skips only that check");
    }
}
