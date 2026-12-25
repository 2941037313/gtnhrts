package com.gtnhrts.rts.automation.production.actions;

import static com.gtnhrts.rts.automation.production.actions.MachineActionTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class MachineActionSharedPortTest {
    @Test
    void loadRequiresHeldLoadClaimSpecificToOrderAndStage() {
        Fixture wrongKind = new Fixture();
        wrongKind.claims = List.of(claim(ClaimKind.RUN, ClaimState.HELD, ORDER, 0, "g-run"));
        MachineActionResult kind = wrongKind.executor().execute(MachineActionKind.LOAD,
                wrongKind.request("load-wrong-kind"));
        assertEquals(ActionOutcome.FAILED, kind.outcome());
        assertEquals(MachineActionExecutor.PORT_BUSY, kind.code());
        assertEquals(0, wrongKind.actuator.calls);

        Fixture released = new Fixture();
        released.claims = List.of(claim(ClaimKind.LOAD, ClaimState.RELEASED, ORDER, 0, "g-load"));
        assertEquals(MachineActionExecutor.PORT_BUSY,
                released.executor().execute(MachineActionKind.LOAD, released.request("load-released")).code());
        assertEquals(0, released.actuator.calls);

        Fixture otherOrder = new Fixture();
        otherOrder.claims = List.of(claim(ClaimKind.LOAD, ClaimState.HELD, "other-order", 0, "g-load"));
        assertEquals(MachineActionExecutor.PORT_BUSY,
                otherOrder.executor().execute(MachineActionKind.LOAD, otherOrder.request("load-other-order")).code());
        assertEquals(0, otherOrder.actuator.calls);

        Fixture otherStage = new Fixture();
        otherStage.claims = List.of(claim(ClaimKind.LOAD, ClaimState.HELD, ORDER, 1, "g-load"));
        assertEquals(MachineActionExecutor.PORT_BUSY,
                otherStage.executor().execute(MachineActionKind.LOAD, otherStage.request("load-other-stage")).code());
        assertEquals(0, otherStage.actuator.calls);
    }

    @Test
    void sharedInputOneMergedDepositCreditsOnlyThisOrderShareAndAcceptsOnlyExplicitGroup() {
        Fixture f = new Fixture();
        f.inputs.put(ORE_KEY, 10);
        f.explicitSharedGroups.add("g-load");
        f.specFields.shares.put(ORE_KEY, 1);
        MachineActionExecutor executor = f.executor();
        MachineActionRequest request = f.request("shared-load-1");
        MachineActionResult result = executor.execute(MachineActionKind.LOAD, request);
        assertEquals(ActionOutcome.CONFIRMED, result.outcome(), result.toString());
        assertEquals(1, f.actuator.calls, "one physical shared feed");
        assertEquals(List.of("LOAD:" + ORE_KEY + ":1"), f.actuator.log);
        assertEquals(11, f.inputs.get(ORE_KEY), "other orders' existing contributions stay untouched");
        assertEquals(1, result.receipts().size(), "only one receipt for this order's share");
        Receipt receipt = result.receipts().get(0);
        assertEquals(1, receipt.expected());
        assertEquals(1, receipt.observed());
        assertTrue(receipt.evidence().contains("shared=true"));
        assertTrue(receipt.evidence().contains("physical=one_deposit"));
        assertFalse(receipt.evidence().contains("physical=sum_of_orders"));
        assertSame(result, executor.execute(MachineActionKind.LOAD, request));
        assertEquals(1, f.actuator.calls, "same actionId never feeds twice");
        assertEquals(11, f.inputs.get(ORE_KEY));

        Fixture unknownGroup = new Fixture();
        unknownGroup.inputs.put(ORE_KEY, 10);
        unknownGroup.specFields.shares.put(ORE_KEY, 1);
        MachineActionResult unknown = unknownGroup.executor().execute(MachineActionKind.LOAD,
                unknownGroup.request("shared-load-unknown"));
        assertEquals(ActionOutcome.FAILED, unknown.outcome());
        assertEquals(MachineActionExecutor.TOPOLOGY_UNKNOWN, unknown.code());
        assertEquals(0, unknownGroup.actuator.calls);
        assertEquals(10, unknownGroup.inputs.get(ORE_KEY));
    }

    @Test
    void sharedDepositUncertainIs008AndPreservesOnlyPriorConfirmedReceipts() {
        Fixture f = new Fixture();
        f.currentRecipe = recipe(false, true);
        f.explicitSharedGroups.add("g-load");
        f.specFields.shares.put(ORE_KEY, 2);
        f.actuator.override = c -> {
            if (c.key().equals(ORE_KEY)) return null;
            f.inputs.merge(c.key(), c.amount(), Integer::sum);
            return MachineActionPorts.Actuation.uncertain(ActionEvidence.of("shared_drop", "unknown"));
        };
        MachineActionExecutor executor = f.executor();
        MachineActionResult result = executor.execute(MachineActionKind.LOAD, f.request("shared-partial-unknown"));
        assertEquals(ActionOutcome.UNCONFIRMED, result.outcome(), result.toString());
        assertEquals(MachineActionExecutor.RECEIPT_UNCONFIRMED, result.code());
        assertEquals(ReceiptKind.LOAD, result.receipts().get(0).kind());
        assertEquals(2, f.actuator.calls);
        assertTrue(result.receipts().stream().anyMatch(r -> r.status() == ReceiptStatus.UNCONFIRMED));
        f.tick++;
        MachineActionResult replay = executor.execute(MachineActionKind.LOAD, f.request("shared-partial-unknown"));
        assertSame(result, replay);
        assertEquals(2, f.actuator.calls, "same runtime returns cached UNCONFIRMED, never replays");
    }

    @Test
    void collectClaimMismatchAndSharedUnknownOrMismatchedOwnerAreAmbiguous012NoWithdraw() {
        for (String mode : List.of("claim", "unknown-shared", "mismatch")) {
            Fixture f = new Fixture();
            f.outputs.put(INGOT_KEY, 4);
            f.outputs.put(SLAG_KEY, 4);
            f.baselines.put(INGOT_KEY, 0);
            f.baselines.put(SLAG_KEY, 0);
            if (mode.equals("claim")) {
                f.claims = List.of(new PortClaim("claim-other", ORDER, 0, "g-out", Set.of("p1"),
                        ClaimKind.COLLECT, ClaimState.HELD, 1L));
            } else if (mode.equals("unknown-shared")) {
                f.overrideObservedOwner = true;
                f.observedOwner = null;
                f.explicitSharedGroups.add("g-out");
            } else {
                f.overrideObservedOwner = true;
                f.observedOwner = new OutputOwner("other-order", 0, CLAIM_COLLECT);
            }
            MachineActionResult result = f.executor().execute(MachineActionKind.COLLECT,
                    f.request("collect-" + mode));
            assertEquals(ActionOutcome.FAILED, result.outcome(), mode + " " + result);
            assertEquals(MachineActionExecutor.OWNERSHIP_AMBIGUOUS, result.code(), mode);
            assertEquals(0, f.actuator.calls, mode);
            assertEquals(4, f.outputs.get(INGOT_KEY), mode);
            assertTrue(result.receipts().isEmpty(), mode);
        }
    }

    @Test
    void collectReceivesPrimaryGuaranteedAndActualProbabilisticExtraWithoutPlanningIt() {
        Fixture f = new Fixture();
        f.withOptionalRecipe();
        f.outputs.put(INGOT_KEY, 4);
        f.outputs.put(SLAG_KEY, 4);
        f.outputs.put(EXTRA_KEY, 2);
        f.baselines.put(INGOT_KEY, 0);
        f.baselines.put(SLAG_KEY, 0);
        f.baselines.put(EXTRA_KEY, 0);
        assertFalse(f.expectedOutputs.containsKey(EXTRA_KEY), "probabilistic extra is not guaranteed expected output");
        MachineActionResult result = f.executor().execute(MachineActionKind.COLLECT, f.request("collect-probability"));
        assertEquals(ActionOutcome.CONFIRMED, result.outcome(), result.toString());
        assertEquals(3, f.actuator.calls);
        Receipt extra = result.receipts().stream().filter(r -> r.key().equals(EXTRA_KEY)).findFirst().orElseThrow();
        assertEquals(2, extra.expected());
        assertEquals(2, extra.observed());
        assertEquals(ReceiptStatus.CONFIRMED, extra.status());
        assertFalse(f.outputs.containsKey(EXTRA_KEY));
    }

    @Test
    void actionsNeverCreateReleaseOrMutateFrozenClaimRecords() {
        Fixture f = new Fixture();
        List<PortClaim> before = List.copyOf(f.claims);
        assertEquals(3, before.size());
        MachineActionExecutor executor = f.executor();
        assertTrue(executor.execute(MachineActionKind.LOAD, f.request("claim-load-op")).confirmed());
        assertEquals(before, f.claims);
        for (PortClaim claim : f.claims) {
            assertEquals(ClaimState.HELD, claim.state());
            assertEquals(1L, claim.acquiredTick());
        }
        assertEquals(0, f.interaction.calls, "neutral seam leaves real port untouched in this slice");
        assertEquals(1, f.actuator.calls);
    }

    private static PortClaim claim(ClaimKind kind, ClaimState state, String order, int stage, String group) {
        return new PortClaim("claim-test", order, stage, group, Set.of("p1"), kind, state, 1L);
    }
}
