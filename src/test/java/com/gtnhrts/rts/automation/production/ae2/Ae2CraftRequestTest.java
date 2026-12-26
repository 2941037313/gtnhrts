package com.gtnhrts.rts.automation.production.ae2;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.plan.Ae2RequestKind;
import com.gtnhrts.rts.api.plan.Ae2RequestState;
import com.gtnhrts.rts.autocore.production.ae2.Ae2ContinuationPlanner;
import com.gtnhrts.rts.autocore.production.ae2.Ae2CraftGate;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class Ae2CraftRequestTest {
    @Test
    void craftRequestNeedsConfirmedCraftableAndNeverWritesPatternsOrCpus() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 0);
        Ae2RequestPort port = env.port();
        env.setCraft(false, 99);
        Ae2Request draft = env.draft("c1", Ae2RequestKind.CRAFT_REQUEST, 3);
        Ae2Request unconfirmed = port.submit(draft);
        assertEquals(Ae2RequestState.FAILED, unconfirmed.state());
        Ae2RequestEvidence.Evidence evidence = Ae2RequestEvidence.decode(unconfirmed.evidence());
        assertEquals("RTS-EXEC-017", evidence.code());
        assertEquals("craftableUnconfirmed", evidence.detail());
        assertEquals(0, env.ledger.reserveCalls);
        assertEquals(0, env.transport.dispatchCount("c1"));
        assertTrue(port.receiptsFor("c1").stream().anyMatch(r -> r.action().equals("REJECTED")));
        int receipts = port.receipts().size();
        assertEquals(unconfirmed, port.submit(draft));
        assertEquals(receipts, port.receipts().size());
        assertEquals(0, env.ledger.reserveCalls);
        assertEquals(0, env.transport.dispatchCount("c1"));

        env.setCraft(true, 2);
        Ae2Request insufficient = port.submit(env.draft("c2", Ae2RequestKind.CRAFT_REQUEST, 3));
        assertEquals(Ae2RequestState.FAILED, insufficient.state());
        assertEquals("RTS-EXEC-017", Ae2RequestEvidence.decode(insufficient.evidence()).code());
        assertEquals("craftableInsufficient", Ae2RequestEvidence.decode(insufficient.evidence()).detail());
        assertEquals(0, env.ledger.reserveCalls);
        assertEquals(0, env.transport.dispatchCount("c2"));
        assertEquals(0, env.ledger.entries.size());

        env.setCraft(true, 3);
        Ae2Request recorded = port.submit(env.draft("c3", Ae2RequestKind.CRAFT_REQUEST, 3));
        assertEquals(Ae2RequestState.RECORDED, recorded.state());
        assertEquals(Ae2RequestKind.CRAFT_REQUEST, recorded.kind());
        assertEquals(1, env.ledger.reserveCalls);
        assertEquals(3, env.ledger.entry("c3").amount);
        assertEquals(0, env.transport.dispatchCount("c3"));
        env.advance(1);
        Ae2Request awaiting = port.poll("c3");
        assertEquals(Ae2RequestState.AWAITING, awaiting.state());
        assertEquals(1, env.transport.dispatchCount("c3"));
        assertEquals(Ae2RequestKind.CRAFT_REQUEST, env.transport.sent.get(0).kind());
        assertEquals(3, env.transport.sent.get(0).requested());
        assertEquals("grid-1", env.transport.sent.get(0).gridIdentity());
        assertEquals(0, env.ledger.entry("c3").confirmed);
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.CONFIRMED, 3,
                "craft-receipt", "", "crafted"));
        Ae2Request confirmed = port.poll("c3");
        assertEquals(Ae2RequestState.CONFIRMED, confirmed.state());
        assertEquals(3, confirmed.confirmed());
        assertEquals(3, env.ledger.entry("c3").confirmed);
        assertEquals(0, env.ledger.remaining(env.ledger.entry("c3")));
        assertEquals(1, env.ledger.entries.size());
        assertEquals(1, env.transport.dispatchCount("c3"));
        assertEquals(1, env.transport.pollCount("c3"));
        assertEquals("", Ae2RequestEvidence.decode(confirmed.evidence()).code());
    }

    @Test
    void craftPartialReceiptUsesRemainingOnlyAfterFreshCraftabilityIsConfirmed() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 0);
        env.setCraft(true, 10);
        Ae2RequestPort port = env.port();
        port.submit(env.draft("c", Ae2RequestKind.CRAFT_REQUEST, 10));
        env.advance(1);
        port.poll("c");
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.PARTIAL, 4,
                "craft-partial", "", "fourCrafted"));
        Ae2Request partial = port.poll("c");
        assertEquals(Ae2RequestState.PARTIAL, partial.state());
        assertEquals(4, partial.confirmed());
        FakeAe2Env.FakeLedger.Entry originalHold = env.ledger.entry("c");
        assertEquals(4, originalHold.confirmed);
        assertEquals(6, originalHold.released);
        assertEquals(0, env.ledger.remaining(originalHold));
        assertEquals("RTS-EXEC-009", Ae2RequestEvidence.decode(partial.evidence()).code());
        Ae2RequestEvidence.Receipt receipt = port.receiptsFor("c").stream()
                .filter(r -> r.action().equals("RECEIPT")).findFirst().orElseThrow();
        assertEquals(Ae2RequestState.PARTIAL, receipt.state());
        assertEquals(4, receipt.observed());
        assertEquals(1, env.transport.dispatchCount("c"));

        env.setCraft(true, 5);
        Ae2ContinuationPlanner.Result notEnough = port.planContinuation("c", "c2", "terminal-1", false);
        assertEquals(Ae2ContinuationPlanner.Outcome.FAILED, notEnough.outcome());
        assertEquals("RTS-EXEC-017", notEnough.code());
        assertEquals("craftableInsufficient", notEnough.detail());
        assertFalse(port.continuationDraft("c", "c2", "terminal-1", false).isPresent());
        assertEquals(1, env.ledger.reserveCalls, "failed continuation planning never reserves");
        assertEquals(1, env.ledger.entries.size());

        env.setCraft(true, 6);
        Ae2ContinuationPlanner.Result plan = port.planContinuation("c", "c2", "terminal-1", false);
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, plan.outcome());
        Ae2Request draft = plan.draft();
        assertEquals("c2", draft.requestId());
        assertEquals("c", draft.continuationOf());
        assertEquals(6, draft.requested());
        assertEquals(0, draft.confirmed());
        assertEquals(Ae2RequestState.DRAFT, draft.state());
        assertEquals(Ae2RequestKind.CRAFT_REQUEST, draft.kind());
        assertEquals(1, env.ledger.reserveCalls);
        Ae2Request continuation = port.submit(draft);
        assertEquals(Ae2RequestState.RECORDED, continuation.state());
        assertEquals("c", continuation.continuationOf());
        assertEquals(2, env.ledger.entries.size());
        FakeAe2Env.FakeLedger.Entry nextHold = env.ledger.entry("c2");
        assertEquals(6, nextHold.amount);
        assertNotEquals(originalHold.id, nextHold.id);
        env.advance(1);
        Ae2Request nextAwaiting = port.poll("c2");
        assertEquals(Ae2RequestState.AWAITING, nextAwaiting.state());
        assertEquals(1, env.transport.dispatchCount("c2"));
        assertEquals(1, env.transport.dispatchCount("c"));
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.CONFIRMED, 6,
                "craft-final", "", "sixCrafted"));
        Ae2Request done = port.poll("c2");
        assertEquals(Ae2RequestState.CONFIRMED, done.state());
        assertEquals(6, done.confirmed());
        assertEquals(6, nextHold.confirmed);
        assertEquals(10, originalHold.confirmed + nextHold.confirmed);
        assertEquals("RTS-EXEC-009", Ae2RequestEvidence.decode(partial.evidence()).code());
        assertEquals("continuationAlreadyExists",
                port.planContinuation("c", "c3", "terminal-1", false).detail());
        assertTrue(port.continuationDraft("c", "c3", "terminal-1", true).isEmpty());
    }

    @Test
    void craftPermissionAndTimeoutAreExplicitAndContinuationNeverAutoSends() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 0);
        env.setCraft(true, 99);
        env.configure(true, false, true, true, true, true, true, 16L, 25L);
        Ae2RequestPort port = env.port();
        Ae2Request syncing = port.submit(env.draft("cf1", Ae2RequestKind.CRAFT_REQUEST, 2));
        assertEquals(Ae2RequestState.FAILED, syncing.state());
        assertEquals("networkNotStable", Ae2RequestEvidence.decode(syncing.evidence()).detail());
        assertEquals(0, env.ledger.reserveCalls);
        assertEquals(0, env.transport.dispatchCount("cf1"));

        env.configure(true, true, true, false, true, true, true, 16L, 25L);
        Ae2Request deniedNew = port.submit(env.draft("cf2", Ae2RequestKind.CRAFT_REQUEST, 2));
        assertEquals(Ae2RequestState.PERMISSION_DENIED, deniedNew.state());
        assertEquals("RTS-EXEC-018", Ae2RequestEvidence.decode(deniedNew.evidence()).code());
        assertEquals(0, env.ledger.reserveCalls);
        assertEquals(0, env.transport.dispatchCount("cf2"));

        env.configure(true, true, true, true, true, true, true, 16L, 25L);
        env.setStock(FakeAe2Env.IRON, 0);
        env.setCraft(true, 4);
        env.openWindow();
        Ae2Request recorded = port.submit(env.draft("cf3", Ae2RequestKind.CRAFT_REQUEST, 4));
        assertEquals(Ae2RequestState.RECORDED, recorded.state());
        env.advance(1);
        Ae2Request awaiting = port.poll("cf3");
        assertEquals(Ae2RequestState.AWAITING, awaiting.state());
        long submitted = awaiting.submittedTick();
        FakeAe2Env.FakeLedger.Entry hold = env.ledger.entry("cf3");
        env.tick = submitted + 120L;
        Ae2Request timedOut = port.poll("cf3");
        assertEquals(Ae2RequestState.STORAGE_UNAVAILABLE, timedOut.state());
        assertEquals(0, timedOut.confirmed());
        assertEquals(4, hold.lost);
        assertEquals("RTS-EXEC-019", Ae2RequestEvidence.decode(timedOut.evidence()).code());
        assertEquals("timeout", Ae2RequestEvidence.decode(timedOut.evidence()).detail());
        assertEquals(1, env.transport.dispatchCount("cf3"));
        env.advance(1);
        assertEquals(timedOut, port.poll("cf3"), "timeout terminal state is never polled or resent again");
        assertEquals(1, env.transport.pollCount("cf3"));
        Ae2ContinuationPlanner.Result manual = port.planContinuation("cf3", "cf3-manual", "terminal-1", false);
        assertEquals(Ae2ContinuationPlanner.Outcome.FAILED, manual.outcome());
        assertEquals("RTS-EXEC-019", manual.code());
        assertEquals("manualNoFailover", manual.detail());
        assertEquals(1, env.ledger.entries.size());
        Ae2ContinuationPlanner.Result automatic = port.planContinuation("cf3", "cf3-auto", "terminal-1", true);
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, automatic.outcome());
        assertEquals(4, automatic.draft().requested());
        assertEquals("cf3", automatic.draft().continuationOf());
        assertEquals(0, automatic.draft().confirmed());
        assertEquals(Ae2RequestKind.CRAFT_REQUEST, automatic.draft().kind());
        assertEquals(1, env.ledger.entries.size(), "automatic continuation is only a draft until explicitly submitted");
        assertEquals(1, env.transport.dispatchCount("cf3-auto") + env.transport.dispatchCount("cf3"));
    }

    @Test
    void craftPermissionDeniedOnInFlightReceiptNeverCountsOrFallsBackToPattern() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 0);
        env.setCraft(true, 5);
        Ae2RequestPort port = env.port();
        port.submit(env.draft("cperm", Ae2RequestKind.CRAFT_REQUEST, 2));
        env.advance(1);
        port.poll("cperm");
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.PERMISSION_DENIED,
                0, "craft-denied", "", "cpuPermissionDenied"));
        Ae2Request denied = port.poll("cperm");
        assertEquals(Ae2RequestState.PERMISSION_DENIED, denied.state());
        assertEquals(0, denied.confirmed());
        FakeAe2Env.FakeLedger.Entry hold = env.ledger.entry("cperm");
        assertEquals(2, hold.lost);
        assertEquals(0, env.ledger.remaining(hold));
        assertEquals("RTS-EXEC-018", Ae2RequestEvidence.decode(denied.evidence()).code());
        assertEquals(1, env.transport.dispatchCount("cperm"));
        assertTrue(port.continuationDraft("cperm", "cperm-next", "terminal-1", true).isEmpty());
        env.advance(1);
        assertEquals(denied, port.poll("cperm"));
        assertEquals(1, env.transport.dispatchCount("cperm"));
    }

    @Test
    void evidenceAndWindowVerifierAreBoundedStableAndFailClosed() {
        Ae2RequestEvidence.Evidence original = new Ae2RequestEvidence.Evidence("RTS-EXEC-019", "timeout",
                "grid a;b/c%", "terminal:1", "receipt=1;2", "resv-1", 2, 123L);
        String token = original.encode();
        assertFalse(token.contains(" "));
        assertTrue(token.startsWith("v=1;code=RTS-EXEC-019;"));
        assertEquals(original, Ae2RequestEvidence.decode(token));
        assertTrue(token.length() < 500);
        assertThrows(IllegalArgumentException.class, () -> Ae2RequestEvidence.decode(token.replace("v=1", "v=2")));
        assertThrows(IllegalArgumentException.class, () -> Ae2RequestEvidence.decode(token + ";extra=1"));
        assertThrows(IllegalArgumentException.class, () -> Ae2RequestEvidence.decode(""));
        assertThrows(IllegalArgumentException.class, () -> Ae2RequestEvidence.decode("%ZZ"));
        assertThrows(IllegalArgumentException.class, () -> new Ae2RequestEvidence.Evidence("bad", "x", "", "",
                "", "", 0, 0L));
        assertThrows(IllegalArgumentException.class, () -> new Ae2RequestEvidence.Evidence("RTS-EXEC-017",
                "bad detail", "", "", "", "", 0, 0L));
        assertThrows(IllegalArgumentException.class, () -> new Ae2RequestEvidence.Evidence("RTS-EXEC-017", "x",
                "", "", "", "", -1, 0L));
        Ae2RequestEvidence.Receipt receipt = new Ae2RequestEvidence.Receipt("ae2receipt:1", "req-1", "RECORDED",
                Ae2RequestState.RECORDED, 2, 0, 0, 0L, token);
        assertEquals(0, receipt.confirmed());
        assertTrue(receipt.evidence().contains("RTS-EXEC-019"));
        assertThrows(IllegalArgumentException.class, () -> new Ae2RequestEvidence.Receipt("id", "req", "bad",
                Ae2RequestState.RECORDED, 1, 0, 0, 0L, "ev"));
        assertThrows(NullPointerException.class, () -> new Ae2RequestEvidence.Receipt("id", "req", "RECORDED",
                null, 1, 0, 0, 0L, "ev"));
        assertThrows(IllegalArgumentException.class, () -> new Ae2RequestEvidence.Receipt("id", "req", "RECORDED",
                Ae2RequestState.RECORDED, 1, 2, 0, 0L, "ev"));

        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        Ae2Request draft = env.draft("window-probe", Ae2RequestKind.WITHDRAW_EXISTING, 1);
        AtomicReference<Ae2WindowVerifier.WindowFact> fact =
                new AtomicReference<>(Ae2WindowVerifier.WindowFact.open("win-1", "terminal-1", 5L));
        Ae2WindowVerifier verifier = new Ae2WindowVerifier((request, tick) -> fact.get());
        assertTrue(verifier.verify(draft, 5L).openConfirmed());
        assertEquals("windowObservationFuture", verifier.verify(draft, 4L).detail());
        fact.set(Ae2WindowVerifier.WindowFact.open("win-1", "terminal-2", 5L));
        Ae2WindowVerifier.Result mismatch = verifier.verify(draft, 5L);
        assertFalse(mismatch.openConfirmed());
        assertEquals("RTS-EXEC-020", mismatch.code());
        assertEquals("windowTerminalMismatch", mismatch.detail());
        fact.set(Ae2WindowVerifier.WindowFact.interrupted("terminal-1", 5L));
        Ae2WindowVerifier.Result interrupted = verifier.verify(draft, 6L);
        assertFalse(interrupted.openConfirmed());
        assertEquals("RTS-EXEC-020", interrupted.code());
        assertEquals("windowInterrupted", interrupted.detail());
        fact.set(Ae2WindowVerifier.WindowFact.denied(Ae2WindowVerifier.State.PERMISSION_DENIED,
                "win-1", "terminal-1", 5L));
        Ae2WindowVerifier.Result denied = verifier.verify(draft, 6L);
        assertEquals("RTS-EXEC-018", denied.code());
        assertEquals("windowPermissionOrRange", denied.detail());
        fact.set(null);
        Ae2WindowVerifier.Result nullFact = verifier.verify(draft, 6L);
        assertEquals("RTS-EXEC-020", nullFact.code());
        assertEquals("windowUnavailable", nullFact.detail());
        Ae2WindowVerifier throwing = new Ae2WindowVerifier((request, tick) -> {
            throw new IllegalStateException("fixture-window-failure");
        });
        Ae2WindowVerifier.Result unavailable = throwing.verify(draft, 6L);
        assertEquals("windowUnavailable", unavailable.detail());
        assertFalse(unavailable.toString().contains("fixture-window-failure"));
        assertThrows(IllegalArgumentException.class, () -> Ae2WindowVerifier.WindowFact.open("", "terminal-1", 1L));
    }
}
