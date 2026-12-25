package com.gtnhrts.rts.automation.production.actions;

import static com.gtnhrts.rts.automation.production.actions.MachineActionTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class MachineActionIdempotencyTest {
    @Test
    void replayConfirmedLoadReturnsSameReceiptAndZeroAdditionalActuation() {
        Fixture f = new Fixture();
        MachineActionExecutor executor = f.executor();
        MachineActionRequest request = f.request("load-idem");
        MachineActionResult original = executor.execute(MachineActionKind.LOAD, request);
        assertEquals(ActionOutcome.CONFIRMED, original.outcome(), original.toString());
        assertEquals(1, f.actuator.calls);
        Receipt receipt = original.receipts().get(0);
        f.tick += 100;
        MachineActionResult replay = executor.execute(MachineActionKind.LOAD, request.withTick(f.tick, f.tick + 500));
        assertSame(original, replay);
        assertEquals(receipt, replay.receipts().get(0));
        assertEquals(1, f.actuator.calls, "confirmed physical action is never replayed");
        assertEquals(4, f.inputs.get(ORE_KEY), "inventory not double-loaded");
        assertEquals(0, f.interaction.calls);
    }

    @Test
    void sameActionIdWithDifferentParametersIs030WithoutLoading() {
        Fixture f = new Fixture();
        MachineActionExecutor executor = f.executor();
        MachineActionResult first = executor.execute(MachineActionKind.LOAD, f.request("same-id"));
        assertEquals(ActionOutcome.CONFIRMED, first.outcome(), first.toString());
        assertEquals(1, f.actuator.calls);
        MachineActionRequest changed = f.request("same-id").withSpec(f.request("same-id").spec()
                .withShares(Map.of(ORE_KEY, 1)));
        MachineActionResult conflict = executor.execute(MachineActionKind.LOAD, changed);
        assertEquals(ActionOutcome.FAILED, conflict.outcome());
        assertEquals(MachineActionExecutor.TRANSITION_ILLEGAL, conflict.code());
        assertEquals("actionId_parameters_differ", conflict.evidence().values().get("reason"));
        assertEquals(1, f.actuator.calls);
        assertEquals(4, f.inputs.get(ORE_KEY));
    }

    @Test
    void uncertainStartAndCollectAreCached008AndReconcileOnlyReads() {
        for (MachineActionKind kind : new MachineActionKind[]{MachineActionKind.START, MachineActionKind.COLLECT}) {
            Fixture f = new Fixture();
            f.configuration = new LinkedHashMap<>(f.config);
            f.inputs.put(ORE_KEY, 4);
            f.outputs.put(SLOT_KEY_INGOT(), 4);
            f.baselines.put(SLOT_KEY_INGOT(), 0);
            f.outputs.put(SLOT_KEY_SLAG(), 4);
            f.baselines.put(SLOT_KEY_SLAG(), 0);
            f.actuator.override = c -> MachineActionPorts.Actuation.uncertain(
                    ActionEvidence.of("lost_ack", "true"));
            MachineActionExecutor executor = f.executor();
            MachineActionRequest request = f.request("uncertain-" + kind.name());
            MachineActionResult first = executor.execute(kind, request);
            assertEquals(ActionOutcome.UNCONFIRMED, first.outcome(), String.valueOf(kind));
            assertEquals(MachineActionExecutor.RECEIPT_UNCONFIRMED, first.code());
            assertEquals(1, first.receipts().size());
            assertEquals(ReceiptStatus.UNCONFIRMED, first.receipts().get(0).status());
            assertEquals(0, first.receipts().get(0).observed());
            assertEquals(1, f.actuator.calls);
            // Player takeover after send must not turn an already-sent unknown action into success/retry.
            f.control.requestPlayerOwnership(com.gtnhrts.rts.api.nav.PlayerControl.Reason.MANUAL_INPUT, 30L);
            f.tick = 30L;
            MachineActionResult replay = executor.execute(kind, f.request("uncertain-" + kind.name()));
            assertSame(first, replay);
            assertEquals(1, f.actuator.calls);
            MachineActionResult reconcile = executor.reconcile(kind, f.request("uncertain-" + kind.name()));
            assertEquals(ActionOutcome.UNCONFIRMED, reconcile.outcome());
            assertEquals(MachineActionExecutor.RECEIPT_UNCONFIRMED, reconcile.code());
            assertEquals("forbidden", reconcile.evidence().values().get("replay"));
            assertSame(first.receipts().get(0), reconcile.receipts().get(0));
            assertEquals(1, f.actuator.calls);
            assertEquals(0, f.interaction.calls);
        }
    }

    @Test
    void freshReconcileWithoutProofIsUncertain008NoActuationAndNoReceiptForge() {
        Fixture f = new Fixture();
        MachineActionExecutor executor = f.executor();
        MachineActionResult untracked = executor.reconcile(MachineActionKind.LOAD, f.request("untracked"));
        assertEquals(ActionOutcome.UNCONFIRMED, untracked.outcome());
        assertEquals(MachineActionExecutor.RECEIPT_UNCONFIRMED, untracked.code());
        assertEquals("no_readonly_proof", untracked.evidence().values().get("reconcile"));
        assertTrue(untracked.receipts().isEmpty());
        assertEquals(0, f.actuator.calls);
        assertEquals(0, f.interaction.calls);
        assertEquals(0, f.inputs.getOrDefault(ORE_KEY, 0));
    }

    @Test
    void evidenceOfAppliedEffectAfterLostRecordIsReconciledConfirmedWithReadOnlyReceipt() {
        Fixture f = new Fixture();
        f.inputs.put(ORE_KEY, 4);
        f.lastActionId = "recover-load";
        MachineActionExecutor executor = f.executor();
        MachineActionRequest request = f.request("recover-load");
        MachineActionResult recovered = executor.reconcile(MachineActionKind.LOAD, request);
        assertEquals(ActionOutcome.CONFIRMED, recovered.outcome(), recovered.toString());
        assertEquals("confirmed_readback", recovered.evidence().values().get("reconcile"));
        assertEquals(1, recovered.receipts().size());
        assertEquals(ReceiptStatus.CONFIRMED, recovered.receipts().get(0).status());
        assertEquals(4, recovered.receipts().get(0).observed());
        assertEquals(0, f.actuator.calls, "reconcile never physically acts");
        assertTrue(executor.execute(MachineActionKind.LOAD, request).confirmed());
        assertEquals(0, f.actuator.calls);

        Fixture absent = new Fixture();
        absent.lastActionId = "recover-load";
        MachineActionResult notProven = absent.executor().reconcile(MachineActionKind.LOAD,
                absent.request("recover-load"));
        assertEquals(ActionOutcome.UNCONFIRMED, notProven.outcome());
        assertTrue(notProven.receipts().isEmpty());
        assertEquals(0, absent.actuator.calls);

        Fixture other = new Fixture();
        other.inputs.put(ORE_KEY, 4);
        other.lastActionId = "some-other-action";
        assertEquals(ActionOutcome.UNCONFIRMED, other.executor().reconcile(MachineActionKind.LOAD,
                other.request("recover-load")).outcome());
    }

    @Test
    void collectNegativeDeltaContradictionIsStale010NoWithdrawAndOldFailedRecordIsNotRetried() {
        Fixture f = new Fixture();
        f.outputs.put(INGOT_KEY, 2);
        f.outputs.put(SLAG_KEY, 4);
        f.baselines.put(INGOT_KEY, 5);
        f.baselines.put(SLAG_KEY, 0);
        MachineActionExecutor executor = f.executor();
        MachineActionResult stale = executor.execute(MachineActionKind.COLLECT, f.request("collect-negative"));
        assertEquals(ActionOutcome.STALE, stale.outcome());
        assertEquals(MachineActionExecutor.RECEIPT_STALE, stale.code());
        assertEquals("negative_output_delta", stale.evidence().values().get("reason"));
        assertTrue(stale.receipts().isEmpty());
        assertEquals(0, f.actuator.calls);
        assertEquals(2, f.outputs.get(INGOT_KEY));
        f.tick += 1;
        assertSame(stale, executor.execute(MachineActionKind.COLLECT, f.request("collect-negative")));

        Fixture wrongPlan = new Fixture();
        wrongPlan.outputs.put(INGOT_KEY, 2);
        wrongPlan.receivedOutputs.put(INGOT_KEY, 99);
        MachineActionResult bad = wrongPlan.executor().execute(MachineActionKind.COLLECT,
                wrongPlan.request("collect-bad-received"));
        assertEquals(ActionOutcome.STALE, bad.outcome());
        assertEquals(MachineActionExecutor.RECEIPT_STALE, bad.code());
        assertEquals(0, wrongPlan.actuator.calls);
    }

    @Test
    void noControlLeaseDeadlineExpiredAndReleasedOrReservedClaimFail028Or006BeforeReadOrAct() {
        Fixture noLease = new Fixture();
        noLease.control.lease = null;
        MachineActionResult lease = noLease.executor().execute(MachineActionKind.LOAD, noLease.request("no-lease"));
        assertEquals(ActionOutcome.FAILED, lease.outcome());
        assertEquals(MachineActionExecutor.NEEDS_ATTENTION, lease.code());
        assertEquals("lease_missing", lease.evidence().values().get("guard"));
        assertEquals(0, noLease.actuator.calls);

        Fixture deadline = new Fixture();
        MachineActionRequest expired = deadline.request("expired");
        MachineActionResult deadlineResult = deadline.executor().execute(MachineActionKind.LOAD,
                expired.withTick(expired.deadlineTick() + 1, expired.deadlineTick() + 1));
        assertEquals(ActionOutcome.FAILED, deadlineResult.outcome());
        assertEquals(MachineActionExecutor.NEEDS_ATTENTION, deadlineResult.code());
        assertEquals("deadline", deadlineResult.evidence().values().get("guard"));
        assertEquals(0, deadline.actuator.calls);

        Fixture reserved = new Fixture();
        reserved.claims = List.of(new PortClaim(CLAIM_LOAD, ORDER, 0, "g-load", java.util.Set.of("in-item"),
                ClaimKind.LOAD, ClaimState.RESERVED, 1L));
        MachineActionResult notHeld = reserved.executor().execute(MachineActionKind.LOAD,
                reserved.request("reserved-claim"));
        assertEquals(ActionOutcome.FAILED, notHeld.outcome());
        assertEquals(MachineActionExecutor.PORT_BUSY, notHeld.code());
        assertEquals(0, reserved.actuator.calls);
    }

    static String SLOT_KEY_INGOT() { return INGOT_KEY; }
    static String SLOT_KEY_SLAG() { return SLAG_KEY; }
}
