package com.gtnhrts.rts.test.autocore.production.ae2;

import static com.gtnhrts.rts.test.autocore.production.ae2.Ae2EmptyNetworkTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.plan.Ae2RequestKind;
import com.gtnhrts.rts.api.plan.Ae2RequestState;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.production.ae2.Ae2ContinuationPlanner;
import com.gtnhrts.rts.autocore.production.ae2.Ae2CraftGate;
import com.gtnhrts.rts.autocore.production.ae2.Ae2NetworkGate;
import java.util.List;
import org.junit.jupiter.api.Test;

final class Ae2ContinuationTest {
    private static StorageSnapshot stock(long amount) {
        return snapshot(Source.AE2_TERMINAL, Confidence.CONFIRMED,
                List.of(entry(IRON, amount, Confidence.CONFIRMED)), List.of());
    }

    private static Ae2NetworkGate.TerminalView fresh(long stock) {
        return view(stock(stock), 16L, 25L);
    }

    private static Ae2ContinuationPlanner.Result plan(Ae2Request original, int observed, String nextId,
            String terminal, boolean automatic, Ae2NetworkGate.TerminalView network,
            Ae2CraftGate.CraftObservation craft) {
        return Ae2ContinuationPlanner.plan(original, observed, nextId, terminal, automatic, network, craft);
    }

    private static Ae2Request partialWithdrawal() {
        return request("orig-withdraw", Ae2RequestKind.WITHDRAW_EXISTING, Ae2RequestState.PARTIAL, 10, 4, 1L);
    }

    @Test
    void partialWithdrawalCreatesFreshRemainingDraftFromFreshConfirmedStock() {
        Ae2Request original = partialWithdrawal();
        Ae2ContinuationPlanner.Result result = plan(original, 4, "cont-1", "terminal-1", false,
                fresh(6), null);
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, result.outcome());
        assertEquals("", result.code());
        Ae2Request draft = result.draft();
        assertNotNull(draft);
        assertEquals("cont-1", draft.requestId());
        assertEquals("orig-withdraw", draft.continuationOf());
        assertEquals(Ae2RequestKind.WITHDRAW_EXISTING, draft.kind());
        assertEquals(Ae2RequestState.DRAFT, draft.state());
        assertEquals(6, draft.requested());
        assertEquals(0, draft.confirmed());
        assertEquals(0L, draft.submittedTick());
        assertEquals(IRON.canonical(), draft.key());
        assertEquals("order-1", draft.orderId());
        assertEquals("stage-1", draft.stageId());
        assertEquals("grid-1", draft.gridIdentity());
        assertEquals("terminal-1", draft.terminalRef());
        assertTrue(draft.evidence().contains("continuation"));
        assertNotEquals(original.requestId(), draft.requestId());
        assertEquals(Ae2RequestState.PARTIAL, original.state(), "planner never mutates the original");
        assertEquals(4, original.confirmed());

        assertFailed(plan(original, 4, "cont-2", "terminal-1", false, fresh(5), null),
                "RTS-EXEC-017", "confirmedStockInsufficient");
        assertFailed(plan(original, 4, "cont-3", "terminal-1", false, fresh(0), null),
                "RTS-EXEC-017", "confirmedStockInsufficient");
        assertFailed(plan(original, 3, "cont-4", "terminal-1", false, fresh(6), null),
                "RTS-EXEC-008", "confirmedMismatch");
        assertFailed(plan(original, 4, "orig-withdraw", "terminal-1", false, fresh(6), null),
                "RTS-EXEC-017", "requestIdInvalid");
        assertFailed(plan(original, 4, " ", "terminal-1", false, fresh(6), null),
                "RTS-EXEC-017", "requestIdInvalid");
        assertFailed(plan(original, 4, "cont-5", "terminal-2", false, fresh(6), null),
                "RTS-EXEC-017", "terminalSwitchNotAllowed");
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE,
                plan(original, 4, "cont-6", "terminal-1", true, fresh(6), null).outcome());
    }

    @Test
    void freshNetworkPermissionsIdentityAndCraftableGateControlContinuation() {
        Ae2Request original = partialWithdrawal();
        Ae2NetworkGate.TerminalView wrongGrid = new TerminalFixture(stock(6)).grid("grid-other").build();
        assertFailed(plan(original, 4, "c1", "terminal-1", false, wrongGrid, null),
                "RTS-EXEC-017", "gridIdentityChanged");
        Ae2NetworkGate.TerminalView denied = view(stock(6)).permission(false).build();
        assertFailed(plan(original, 4, "c2", "terminal-1", false, denied, null),
                "RTS-EXEC-018", "permissionOrRange");
        Ae2NetworkGate.TerminalView noPower = view(stock(6)).power(false).build();
        assertFailed(plan(original, 4, "c3", "terminal-1", false, noPower, null),
                "RTS-EXEC-019", "powerOrAccessPoint");
        Ae2NetworkGate.TerminalView stale = view(stock(6)).stable(15L).build();
        assertFailed(plan(original, 4, "c4", "terminal-1", false, stale, null),
                "RTS-EXEC-017", "networkNotStable");
        Ae2NetworkGate.TerminalView empty = view(snapshot(Source.AE2_TERMINAL, Confidence.CONFIRMED,
                List.of(), List.of()), 16L, 25L);
        assertFailed(plan(original, 4, "c5", "terminal-1", false, empty, null),
                "RTS-EXEC-017", "confirmedStockInsufficient");
        assertFailed(plan(original, 4, "c6", "terminal-1", false, null, null),
                "RTS-EXEC-017", "terminalMissing");

        Ae2Request craftOriginal = request("orig-craft", Ae2RequestKind.CRAFT_REQUEST,
                Ae2RequestState.PARTIAL, 10, 4, 1L);
        Ae2CraftGate.CraftObservation craft6 = craft(true, 6);
        Ae2ContinuationPlanner.Result continuation = plan(craftOriginal, 4, "craft-next",
                "terminal-1", false, empty, craft6);
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, continuation.outcome());
        assertEquals(Ae2RequestKind.CRAFT_REQUEST, continuation.draft().kind());
        assertEquals(6, continuation.draft().requested());
        assertEquals(0, continuation.draft().confirmed());
        assertEquals("orig-craft", continuation.draft().continuationOf());
        assertFailed(plan(craftOriginal, 4, "craft-next2", "terminal-1", false, empty, craft(true, 5)),
                "RTS-EXEC-017", "craftableInsufficient");
        assertFailed(plan(craftOriginal, 4, "craft-next3", "terminal-1", false, empty, craft(false, 99)),
                "RTS-EXEC-017", "craftableUnconfirmed");
        assertFailed(plan(craftOriginal, 4, "craft-next4", "terminal-1", false, empty, null),
                "RTS-EXEC-017", "craftableUnconfirmed");
        assertFailed(plan(craftOriginal, 4, "craft-next5", "terminal-1", false, denied, craft6),
                "RTS-EXEC-018", "permissionOrRange");
    }

    @Test
    void manualStorageFailureNeverFailsOverButAutomaticContinuationKeepsNetworkIdentity() {
        Ae2Request original = request("orig-storage", Ae2RequestKind.WITHDRAW_EXISTING,
                Ae2RequestState.STORAGE_UNAVAILABLE, 10, 4, 1L);
        assertFailed(plan(original, 4, "auto-no", "terminal-1", false, fresh(6), null),
                "RTS-EXEC-019", "manualNoFailover");
        Ae2ContinuationPlanner.Result automaticSame = plan(original, 4, "auto-same", "terminal-1", true,
                fresh(6), null);
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, automaticSame.outcome());
        assertEquals(6, automaticSame.draft().requested());
        assertEquals("orig-storage", automaticSame.draft().continuationOf());
        Ae2ContinuationPlanner.Result automaticOtherTerminal = plan(original, 4, "auto-other", "terminal-2",
                true, fresh(6), null);
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, automaticOtherTerminal.outcome());
        assertEquals("terminal-2", automaticOtherTerminal.draft().terminalRef());
        assertEquals("grid-1", automaticOtherTerminal.draft().gridIdentity(), "never changes network identity");
        assertFailed(plan(original, 4, "auto-grid", "terminal-2", true,
                new TerminalFixture(stock(6)).grid("grid-2").build(), null), "RTS-EXEC-017", "gridIdentityChanged");
        assertFailed(plan(original, 4, "auto-perm", "terminal-2", true,
                view(stock(6)).permission(false).build(), null), "RTS-EXEC-018", "permissionOrRange");
        assertFailed(plan(original, 4, "auto-short", "terminal-2", true, fresh(5), null),
                "RTS-EXEC-017", "confirmedStockInsufficient");

        Ae2Request timedOut = request("orig-timeout", Ae2RequestKind.CRAFT_REQUEST,
                Ae2RequestState.TIMEOUT, 5, 0, 1L);
        assertFailed(plan(timedOut, 0, "timeout-manual", "terminal-1", false, fresh(0), craft(true, 5)),
                "RTS-EXEC-019", "manualNoFailover");
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, plan(timedOut, 0, "timeout-auto",
                "terminal-1", true, fresh(0), craft(true, 5)).outcome());
    }

    @Test
    void inflightFailedConfirmedAndInterruptedRequestsNeverOpenASecondRequest() {
        for (Ae2RequestState state : List.of(Ae2RequestState.RECORDED, Ae2RequestState.SUBMITTED,
                Ae2RequestState.AWAITING, Ae2RequestState.WINDOW_INTERRUPTED)) {
            Ae2Request inFlight = request("inflight-" + state, Ae2RequestKind.WITHDRAW_EXISTING, state, 10, 4, 2L);
            Ae2ContinuationPlanner.Result result = plan(inFlight, 4, "next-" + state, "terminal-1", true,
                    fresh(10), null);
            assertEquals(Ae2ContinuationPlanner.Outcome.NONE, result.outcome(), state.name());
            assertNull(result.draft());
        }
        Ae2Request failed = request("failed", Ae2RequestKind.WITHDRAW_EXISTING, Ae2RequestState.FAILED, 10, 4, 2L);
        assertEquals(Ae2ContinuationPlanner.Outcome.NONE,
                plan(failed, 4, "next-failed", "terminal-1", true, fresh(10), null).outcome());
        Ae2Request denied = request("denied", Ae2RequestKind.WITHDRAW_EXISTING,
                Ae2RequestState.PERMISSION_DENIED, 10, 0, 2L);
        assertEquals(Ae2ContinuationPlanner.Outcome.NONE,
                plan(denied, 0, "next-denied", "terminal-1", true, fresh(10), null).outcome());
        Ae2Request confirmed = request("confirmed", Ae2RequestKind.WITHDRAW_EXISTING,
                Ae2RequestState.CONFIRMED, 10, 10, 2L);
        Ae2ContinuationPlanner.Result complete = plan(confirmed, 10, "next-complete", "terminal-1", true,
                fresh(10), null);
        assertEquals(Ae2ContinuationPlanner.Outcome.NONE, complete.outcome());
        assertEquals("alreadyComplete", complete.detail());
        Ae2Request zeroRemaining = request("zero", Ae2RequestKind.WITHDRAW_EXISTING,
                Ae2RequestState.PARTIAL, 10, 10, 2L);
        assertEquals("alreadyComplete", plan(zeroRemaining, 10, "next-zero", "terminal-1", false,
                fresh(10), null).detail());
    }

    @Test
    void resultInvariantsRejectMissingDraftAndBlankDetail() {
        Ae2Request draft = draft("d", Ae2RequestKind.WITHDRAW_EXISTING, 1);
        assertThrows(IllegalArgumentException.class, () -> new Ae2ContinuationPlanner.Result(
                Ae2ContinuationPlanner.Outcome.CONTINUE, null, "", "ok"));
        assertThrows(IllegalArgumentException.class, () -> new Ae2ContinuationPlanner.Result(
                Ae2ContinuationPlanner.Outcome.CONTINUE, draft, "RTS-EXEC-017", "failed"));
        assertThrows(IllegalArgumentException.class, () -> new Ae2ContinuationPlanner.Result(
                Ae2ContinuationPlanner.Outcome.NONE, draft, "", "none"));
        assertThrows(IllegalArgumentException.class, () -> new Ae2ContinuationPlanner.Result(
                Ae2ContinuationPlanner.Outcome.NONE, null, "", " "));
    }

    private static void assertFailed(Ae2ContinuationPlanner.Result result, String code, String detail) {
        assertEquals(Ae2ContinuationPlanner.Outcome.FAILED, result.outcome(), detail);
        assertNull(result.draft());
        assertEquals(code, result.code());
        assertEquals(detail, result.detail());
    }
}
