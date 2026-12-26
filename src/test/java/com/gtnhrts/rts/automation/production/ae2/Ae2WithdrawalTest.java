package com.gtnhrts.rts.automation.production.ae2;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.ledger.*;
import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.plan.Ae2RequestKind;
import com.gtnhrts.rts.api.plan.Ae2RequestState;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.MatchMode;
import com.gtnhrts.rts.api.resource.ResourceAmount;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.api.storage.SlotRef;
import com.gtnhrts.rts.api.storage.Source;
import com.gtnhrts.rts.api.storage.StorageEntry;
import com.gtnhrts.rts.api.storage.StorageId;
import com.gtnhrts.rts.api.storage.StorageSnapshot;
import com.gtnhrts.rts.autocore.production.ae2.Ae2ContinuationPlanner;
import com.gtnhrts.rts.autocore.production.ae2.Ae2CraftGate;
import com.gtnhrts.rts.autocore.production.ae2.Ae2RequestTracker;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;
import org.junit.jupiter.api.Test;

final class Ae2WithdrawalTest {
    @Test
    void withdrawRecordsSupplyBeforeOneDispatchAndCountsOnlyConfirmedReceipt() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 10);
        Ae2RequestPort port = env.port();
        Ae2Request draft = env.draft("w1", Ae2RequestKind.WITHDRAW_EXISTING, 4);
        Ae2Request recorded = port.submit(draft);
        assertEquals(Ae2RequestState.RECORDED, recorded.state());
        assertEquals(0L, recorded.submittedTick());
        assertEquals(0, recorded.confirmed());
        assertEquals(4, recorded.requested());
        assertEquals(1, env.ledger.reserveCalls);
        FakeAe2Env.FakeLedger.Entry reservation = env.ledger.entry("w1");
        assertEquals(4, reservation.amount);
        assertEquals(0, reservation.confirmed);
        assertEquals(4, env.ledger.remaining(reservation));
        assertEquals(0, env.transport.dispatchCount("w1"), "no transport dispatch before the first poll");
        assertEquals(0, env.transport.pollCount("w1"));
        Ae2RequestEvidence.Evidence evidence = Ae2RequestEvidence.decode(recorded.evidence());
        assertEquals("recorded", evidence.detail());
        assertEquals("grid-1", evidence.gridIdentity());
        assertEquals("terminal-1", evidence.terminalRef());
        assertEquals(reservation.id.canonical(), evidence.reservationId());
        assertTrue(port.receiptsFor("w1").stream().anyMatch(r -> r.action().equals("RECORDED")));
        int receiptCount = port.receipts().size();

        env.advance(1);
        Ae2Request duplicate = port.submit(draft);
        assertEquals(recorded, duplicate, "same requestId is idempotent: no second record, reserve or send");
        assertEquals(1, env.ledger.reserveCalls);
        assertEquals(1, env.ledger.entries.size());
        assertEquals(receiptCount, port.receipts().size());
        assertEquals(0, env.transport.dispatchCount("w1"));

        Ae2Request awaiting = port.poll("w1");
        assertEquals(Ae2RequestState.AWAITING, awaiting.state());
        assertEquals(1L, awaiting.submittedTick());
        assertEquals(0, awaiting.confirmed());
        assertEquals(1, env.transport.dispatchCount("w1"));
        assertEquals(0, env.transport.pollCount("w1"), "dispatch poll returns before querying a receipt");
        assertEquals(0, reservation.confirmed);
        assertEquals(4, env.ledger.remaining(reservation));
        assertTrue(port.receiptsFor("w1").stream().anyMatch(r -> r.action().equals("SUBMITTED")));
        assertTrue(port.receiptsFor("w1").stream().anyMatch(r -> r.action().equals("AWAITING")));

        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.CONFIRMED, 4,
                "rcpt-1", "", "delivered"));
        Ae2Request confirmed = port.poll("w1");
        assertEquals(Ae2RequestState.CONFIRMED, confirmed.state());
        assertEquals(4, confirmed.confirmed());
        assertEquals(4, reservation.confirmed);
        assertEquals(0, env.ledger.remaining(reservation));
        assertEquals(1, env.transport.dispatchCount("w1"));
        assertEquals(1, env.transport.pollCount("w1"));
        Ae2RequestEvidence.Evidence confirmedEvidence = Ae2RequestEvidence.decode(confirmed.evidence());
        assertEquals("", confirmedEvidence.code());
        assertEquals("receiptConfirmed", confirmedEvidence.detail());
        assertEquals("rcpt-1", confirmedEvidence.receiptRef());
        Ae2RequestEvidence.Receipt receipt = port.receiptsFor("w1").stream()
                .filter(r -> r.action().equals("RECEIPT")).findFirst().orElseThrow();
        assertEquals(Ae2RequestState.CONFIRMED, receipt.state());
        assertEquals(4, receipt.observed());
        assertEquals(4, receipt.confirmed());

        int settledReceipts = port.receipts().size();
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.CONFIRMED, 4,
                "rcpt-duplicate", "", "duplicate"));
        Ae2Request terminal = port.poll("w1");
        assertEquals(confirmed, terminal, "terminal request is never polled/confirmed twice");
        assertEquals(settledReceipts, port.receipts().size());
        assertEquals(4, reservation.confirmed);
        assertEquals(1, env.transport.dispatchCount("w1"));
        assertEquals(1, env.transport.pollCount("w1"));
        assertEquals(confirmed, port.submit(draft));
        assertEquals(1, env.ledger.reserveCalls);
    }

    @Test
    void unconfirmedOrStaleReceiptsNeverCountAnd120TickTimeoutLosesHoldWithoutResend() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 10);
        Ae2RequestPort port = env.port();
        port.submit(env.draft("w2", Ae2RequestKind.WITHDRAW_EXISTING, 10));
        env.advance(1);
        Ae2Request awaiting = port.poll("w2");
        assertEquals(Ae2RequestState.AWAITING, awaiting.state());
        long submitted = awaiting.submittedTick();
        FakeAe2Env.FakeLedger.Entry hold = env.ledger.entry("w2");

        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.UNCONFIRMED, 10,
                "rcpt-u", "", "unconfirmed"));
        Ae2Request unconfirmed = port.poll("w2");
        assertEquals(Ae2RequestState.AWAITING, unconfirmed.state());
        assertEquals(0, unconfirmed.confirmed());
        assertEquals(0, hold.confirmed);
        assertEquals(10, env.ledger.remaining(hold));
        Ae2RequestEvidence.Evidence unconfirmedEvidence = Ae2RequestEvidence.decode(unconfirmed.evidence());
        assertEquals("RTS-EXEC-008", unconfirmedEvidence.code());
        assertEquals("unconfirmed", unconfirmedEvidence.detail());
        assertEquals("rcpt-u", unconfirmedEvidence.receiptRef());
        assertTrue(port.receiptsFor("w2").stream().anyMatch(r -> r.action().equals("RECEIPT_UNCONFIRMED")));

        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.STALE, 10,
                "rcpt-s", "", "stale"));
        Ae2Request stale = port.poll("w2");
        assertEquals(Ae2RequestState.AWAITING, stale.state());
        assertEquals(0, stale.confirmed());
        assertEquals(0, hold.confirmed);
        assertEquals("RTS-EXEC-010", Ae2RequestEvidence.decode(stale.evidence()).code());

        env.advance(1);
        Ae2Request pending = port.poll("w2");
        assertEquals(Ae2RequestState.AWAITING, pending.state());
        assertEquals(0, pending.confirmed());
        assertEquals(1, env.transport.dispatchCount("w2"));
        assertTrue(env.transport.pollCount("w2") >= 3);

        env.tick = submitted + 120L;
        Ae2Request timeout = port.poll("w2");
        assertEquals(Ae2RequestState.STORAGE_UNAVAILABLE, timeout.state());
        assertEquals(0, timeout.confirmed());
        assertEquals(0, hold.confirmed);
        assertEquals(10, hold.lost, "unconfirmed in-flight supply is lost on timeout, not counted");
        assertEquals(0, env.ledger.remaining(hold));
        Ae2RequestEvidence.Evidence timeoutEvidence = Ae2RequestEvidence.decode(timeout.evidence());
        assertEquals("RTS-EXEC-019", timeoutEvidence.code());
        assertEquals("timeout", timeoutEvidence.detail());
        assertTrue(port.receiptsFor("w2").stream().anyMatch(r -> r.action().equals("TIMEOUT")));
        int pollsAtTimeout = env.transport.pollCount("w2");
        env.tick = submitted + 500L;
        Ae2Request terminal = port.poll("w2");
        assertEquals(Ae2RequestState.STORAGE_UNAVAILABLE, terminal.state());
        assertEquals(1, env.transport.dispatchCount("w2"), "timeout never resends the same requestId");
        assertEquals(pollsAtTimeout, env.transport.pollCount("w2"));
        assertEquals(10, hold.lost);
        assertEquals(timeout, port.submit(env.draft("w2", Ae2RequestKind.WITHDRAW_EXISTING, 10)));
        assertEquals(1, env.ledger.reserveCalls);
    }

    @Test
    void partialWithdrawalSettlesConfirmedAndContinuesWithNewIdOnlyRemaining() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 10);
        Ae2RequestPort port = env.port();
        port.submit(env.draft("w3", Ae2RequestKind.WITHDRAW_EXISTING, 10));
        env.advance(1);
        port.poll("w3");
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.PARTIAL, 4,
                "rcpt-partial", "", "fourDelivered"));
        Ae2Request partial = port.poll("w3");
        assertEquals(Ae2RequestState.PARTIAL, partial.state());
        assertEquals(4, partial.confirmed());
        FakeAe2Env.FakeLedger.Entry originalHold = env.ledger.entry("w3");
        assertEquals(4, originalHold.confirmed);
        assertEquals(6, originalHold.released);
        assertEquals(0, env.ledger.remaining(originalHold));
        Ae2RequestEvidence.Evidence partialEvidence = Ae2RequestEvidence.decode(partial.evidence());
        assertEquals("RTS-EXEC-009", partialEvidence.code());
        assertEquals("receiptPartial", partialEvidence.detail());
        assertEquals("rcpt-partial", partialEvidence.receiptRef());
        Ae2RequestEvidence.Receipt partialReceipt = port.receiptsFor("w3").stream()
                .filter(r -> r.action().equals("RECEIPT")).findFirst().orElseThrow();
        assertEquals(Ae2RequestState.PARTIAL, partialReceipt.state());
        assertEquals(4, partialReceipt.observed());
        env.advance(1);
        assertEquals(partial, port.poll("w3"), "PARTIAL is terminal for the original id and is never replayed");
        assertEquals(1, env.transport.dispatchCount("w3"));
        assertEquals(1, env.ledger.entries.size());

        env.setStock(FakeAe2Env.IRON, 6);
        Ae2ContinuationPlanner.Result plan = port.planContinuation("w3", "w3-cont", "terminal-1", false);
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, plan.outcome());
        Ae2Request draft = plan.draft();
        assertEquals("w3-cont", draft.requestId());
        assertEquals("w3", draft.continuationOf());
        assertEquals(6, draft.requested());
        assertEquals(0, draft.confirmed());
        assertEquals(Ae2RequestState.DRAFT, draft.state());
        assertEquals(Ae2RequestKind.WITHDRAW_EXISTING, draft.kind());
        assertEquals(1, env.ledger.reserveCalls, "planning a continuation has no ledger/world side effect");
        Ae2Request continuation = port.submit(draft);
        assertEquals(Ae2RequestState.RECORDED, continuation.state());
        assertEquals("w3", continuation.continuationOf());
        assertEquals(2, env.ledger.entries.size());
        FakeAe2Env.FakeLedger.Entry nextHold = env.ledger.entry("w3-cont");
        assertEquals(6, nextHold.amount);
        assertEquals(0, nextHold.confirmed);
        assertNotEquals(originalHold.id, nextHold.id);
        assertEquals(6, originalHold.released);
        assertEquals(1, env.transport.dispatchCount("w3"));
        assertEquals(0, env.transport.dispatchCount("w3-cont"));
        assertEquals("continuationAlreadyExists",
                port.planContinuation("w3", "w3-second", "terminal-1", false).detail());
        assertTrue(port.continuationDraft("w3", "w3-second", "terminal-1", true).isEmpty());
        assertEquals(2, env.ledger.entries.size(), "a second continuation cannot reserve anything");

        env.advance(1);
        Ae2Request nextAwaiting = port.poll("w3-cont");
        assertEquals(Ae2RequestState.AWAITING, nextAwaiting.state());
        assertEquals(1, env.transport.dispatchCount("w3-cont"));
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.CONFIRMED, 6,
                "rcpt-final", "", "sixDelivered"));
        Ae2Request fully = port.poll("w3-cont");
        assertEquals(Ae2RequestState.CONFIRMED, fully.state());
        assertEquals(6, fully.confirmed());
        assertEquals(6, nextHold.confirmed);
        assertEquals(0, env.ledger.remaining(nextHold));
        assertEquals(10, originalHold.confirmed + nextHold.confirmed);
        assertEquals(1, env.transport.dispatchCount("w3"), "the original requestId was dispatched only once");
        assertEquals(1, env.transport.dispatchCount("w3-cont"));
        assertEquals(4, partial.confirmed(), "old projection stays immutable");
    }

    @Test
    void storageUnavailableManualFailsWhileAutomaticContinuationRequiresFreshUsableFacts() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 10);
        Ae2RequestPort port = env.port();
        port.submit(env.draft("w4", Ae2RequestKind.WITHDRAW_EXISTING, 10));
        env.advance(1);
        port.poll("w4");
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.STORAGE_UNAVAILABLE,
                0, "unavail-1", "", "powerLost"));
        Ae2Request failed = port.poll("w4");
        assertEquals(Ae2RequestState.STORAGE_UNAVAILABLE, failed.state());
        assertEquals(0, failed.confirmed());
        FakeAe2Env.FakeLedger.Entry hold = env.ledger.entry("w4");
        assertEquals(10, hold.lost);
        assertTrue(port.receiptsFor("w4").stream().anyMatch(r -> r.action().equals("FAILED")));
        Ae2ContinuationPlanner.Result manual = port.planContinuation("w4", "w4-manual", "terminal-1", false);
        assertEquals(Ae2ContinuationPlanner.Outcome.FAILED, manual.outcome());
        assertEquals("RTS-EXEC-019", manual.code());
        assertEquals("manualNoFailover", manual.detail());
        assertTrue(port.continuationDraft("w4", "w4-manual", "terminal-1", false).isEmpty());
        assertEquals(1, env.ledger.entries.size());
        assertEquals(1, env.transport.dispatchCount("w4"));

        Ae2ContinuationPlanner.Result sameTerminal = port.planContinuation("w4", "w4-auto", "terminal-1", true);
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, sameTerminal.outcome());
        assertEquals("w4", sameTerminal.draft().continuationOf());
        assertEquals(10, sameTerminal.draft().requested());
        assertEquals(1, env.ledger.entries.size(), "planning alone never reserves or sends");

        env.setTerminalRef("terminal-2");
        env.setStock(FakeAe2Env.IRON, 10);
        env.openWindow();
        Ae2ContinuationPlanner.Result otherTerminal = port.planContinuation("w4", "w4-auto2", "terminal-2", true);
        assertEquals(Ae2ContinuationPlanner.Outcome.CONTINUE, otherTerminal.outcome());
        assertEquals("terminal-2", otherTerminal.draft().terminalRef());
        assertEquals("grid-1", otherTerminal.draft().gridIdentity(), "automatic failover never changes gridIdentity");
        env.configure(true, true, true, false, true, true, true, 16L, 25L);
        Ae2ContinuationPlanner.Result denied = port.planContinuation("w4", "w4-denied", "terminal-2", true);
        assertEquals(Ae2ContinuationPlanner.Outcome.FAILED, denied.outcome());
        assertEquals("RTS-EXEC-018", denied.code());
        assertEquals(1, env.ledger.entries.size());
        assertEquals(1, env.transport.dispatchCount("w4"));
    }

    @Test
    void twoConsecutiveWindowInterruptsFailAndLoseHoldWithoutReplay() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 10);
        Ae2RequestPort port = env.port();
        port.submit(env.draft("w5", Ae2RequestKind.WITHDRAW_EXISTING, 5));
        env.advance(1);
        port.poll("w5");
        FakeAe2Env.FakeLedger.Entry hold = env.ledger.entry("w5");
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.WINDOW_INTERRUPTED,
                0, "window-1", "", "playerClosed"));
        Ae2Request first = port.poll("w5");
        assertEquals(Ae2RequestState.WINDOW_INTERRUPTED, first.state());
        assertEquals(0, first.confirmed());
        assertEquals(0, hold.lost, "first interruption keeps in-flight supply reserved pending reconciliation");
        Ae2RequestEvidence.Evidence firstEvidence = Ae2RequestEvidence.decode(first.evidence());
        assertEquals("RTS-EXEC-020", firstEvidence.code());
        assertEquals("playerClosed", firstEvidence.detail());
        assertEquals(1, firstEvidence.interruptions());
        assertEquals(1, env.transport.dispatchCount("w5"));

        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.WINDOW_INTERRUPTED,
                0, "window-2", "", "playerClosed"));
        Ae2Request limited = port.poll("w5");
        assertEquals(Ae2RequestState.FAILED, limited.state());
        assertEquals(0, limited.confirmed());
        assertEquals(2, Ae2RequestEvidence.decode(limited.evidence()).interruptions());
        assertEquals("windowInterruptLimit", Ae2RequestEvidence.decode(limited.evidence()).detail());
        assertEquals(5, hold.lost);
        assertEquals(0, env.ledger.remaining(hold));
        assertEquals(1, env.transport.dispatchCount("w5"));
        assertTrue(port.receiptsFor("w5").stream().anyMatch(r -> r.action().equals("WINDOW_INTERRUPTED")));
        env.advance(1);
        assertEquals(limited, port.poll("w5"));
        assertEquals(1, env.transport.dispatchCount("w5"), "failed window request is never re-sent or polled again");
        assertEquals(2, env.transport.pollCount("w5"), "the two interrupted polls were reconciled; FAILED adds none");
        assertTrue(port.continuationDraft("w5", "w5-next", "terminal-1", true).isEmpty(),
                "FAILED/window limit never opens another request");
    }

    @Test
    void permissionDeniedDuringFlightIsTerminalAndNeverFailsOverOrCounts() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 10);
        Ae2RequestPort port = env.port();
        port.submit(env.draft("w6", Ae2RequestKind.WITHDRAW_EXISTING, 3));
        env.advance(1);
        port.poll("w6");
        FakeAe2Env.FakeLedger.Entry hold = env.ledger.entry("w6");
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.PERMISSION_DENIED,
                0, "deny-1", "", "permissionRevoked"));
        Ae2Request denied = port.poll("w6");
        assertEquals(Ae2RequestState.PERMISSION_DENIED, denied.state());
        assertEquals(0, denied.confirmed());
        assertEquals(3, hold.lost);
        assertEquals(0, env.ledger.remaining(hold));
        Ae2RequestEvidence.Evidence evidence = Ae2RequestEvidence.decode(denied.evidence());
        assertEquals("RTS-EXEC-018", evidence.code());
        assertEquals("permissionRevoked", evidence.detail());
        assertTrue(port.receiptsFor("w6").stream().anyMatch(r -> r.action().equals("FAILED")));
        env.advance(1);
        assertEquals(denied, port.poll("w6"));
        assertEquals(1, env.transport.dispatchCount("w6"));
        assertEquals(1, env.transport.pollCount("w6"));
        assertTrue(port.continuationDraft("w6", "w6-auto", "terminal-1", true).isEmpty());
        assertEquals(1, env.ledger.entries.size());
    }

    @Test
    void unsyncedEmptyInsufficientIdentityPermissionPowerAndWindowRejectBeforeReserveOrDispatch() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 0);
        Ae2RequestPort port = env.port();
        Ae2Request empty = port.submit(env.draft("e1", Ae2RequestKind.WITHDRAW_EXISTING, 1));
        assertEquals(Ae2RequestState.FAILED, empty.state());
        Ae2RequestEvidence.Evidence emptyEvidence = Ae2RequestEvidence.decode(empty.evidence());
        assertEquals("RTS-EXEC-017", emptyEvidence.code());
        assertEquals("insufficientConfirmedStock", emptyEvidence.detail());
        assertTrue(port.receiptsFor("e1").stream().anyMatch(r -> r.action().equals("REJECTED")));

        env.setStock(FakeAe2Env.IRON, 5);
        Ae2Request shortStock = port.submit(env.draft("e2", Ae2RequestKind.WITHDRAW_EXISTING, 6));
        assertEquals(Ae2RequestState.FAILED, shortStock.state());
        assertEquals("insufficientConfirmedStock", Ae2RequestEvidence.decode(shortStock.evidence()).detail());

        env.setGrid("grid-2");
        Ae2Request wrongGrid = port.submit(env.draft("e3", Ae2RequestKind.WITHDRAW_EXISTING, 1));
        assertEquals(Ae2RequestState.FAILED, wrongGrid.state());
        assertEquals("RTS-EXEC-017", Ae2RequestEvidence.decode(wrongGrid.evidence()).code());
        env.setGrid("grid-1");

        env.setStock(FakeAe2Env.IRON, 5);
        env.configure(true, false, true, true, true, true, true, 16L, 25L);
        Ae2Request syncing = port.submit(env.draft("e4", Ae2RequestKind.WITHDRAW_EXISTING, 1));
        assertEquals(Ae2RequestState.FAILED, syncing.state());
        assertEquals("networkNotStable", Ae2RequestEvidence.decode(syncing.evidence()).detail());
        env.setStock(FakeAe2Env.IRON, 5);
        env.configure(true, true, true, false, true, true, true, 16L, 25L);
        Ae2Request denied = port.submit(env.draft("p1", Ae2RequestKind.WITHDRAW_EXISTING, 1));
        assertEquals(Ae2RequestState.PERMISSION_DENIED, denied.state());
        assertEquals("RTS-EXEC-018", Ae2RequestEvidence.decode(denied.evidence()).code());
        assertEquals("permissionOrRange", Ae2RequestEvidence.decode(denied.evidence()).detail());
        int receipts = port.receipts().size();
        assertEquals(denied, port.submit(env.draft("p1", Ae2RequestKind.WITHDRAW_EXISTING, 1)));
        assertEquals(receipts, port.receipts().size());
        env.setStock(FakeAe2Env.IRON, 5);
        env.configure(true, true, true, true, true, false, true, 16L, 25L);
        Ae2Request power = port.submit(env.draft("p2", Ae2RequestKind.WITHDRAW_EXISTING, 1));
        assertEquals(Ae2RequestState.STORAGE_UNAVAILABLE, power.state());
        assertEquals("RTS-EXEC-019", Ae2RequestEvidence.decode(power.evidence()).code());
        assertEquals("powerOrAccessPoint", Ae2RequestEvidence.decode(power.evidence()).detail());
        env.setStock(FakeAe2Env.IRON, 5);
        env.interruptWindow();
        Ae2Request window = port.submit(env.draft("wi1", Ae2RequestKind.WITHDRAW_EXISTING, 1));
        assertEquals(Ae2RequestState.FAILED, window.state());
        assertEquals("RTS-EXEC-020", Ae2RequestEvidence.decode(window.evidence()).code());
        assertEquals("windowInterrupted", Ae2RequestEvidence.decode(window.evidence()).detail());
        assertEquals(0, env.ledger.reserveCalls);
        assertEquals(0, env.ledger.entries.size());
        assertEquals(0, env.transport.dispatchCount("e1"));
        assertEquals(0, env.transport.dispatchCount("e2"));
        assertEquals(0, env.transport.dispatchCount("e3"));
        assertEquals(0, env.transport.dispatchCount("e4"));
        assertEquals(0, env.transport.dispatchCount("p1"));
        assertEquals(0, env.transport.dispatchCount("p2"));
        assertEquals(0, env.transport.dispatchCount("wi1"));
        assertEquals(0, env.transport.pollCalls);
    }

    @Test
    void ledgerFailureAndConfirmFailureAreExplicitAndNeverCountOrSendTwice() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 5);
        env.ledger.failNextReserve = true;
        Ae2RequestPort port = env.port();
        Ae2Request rejected = port.submit(env.draft("l1", Ae2RequestKind.WITHDRAW_EXISTING, 1));
        assertEquals(Ae2RequestState.FAILED, rejected.state());
        Ae2RequestEvidence.Evidence rejectEvidence = Ae2RequestEvidence.decode(rejected.evidence());
        assertEquals("RTS-RES-004", rejectEvidence.code());
        assertEquals("ledgerReserveRejected", rejectEvidence.detail());
        assertEquals(0, env.ledger.entries.size());
        assertEquals(0, env.transport.dispatchCount("l1"));
        assertEquals(1, env.ledger.reserveCalls);
        assertEquals(rejected, port.submit(env.draft("l1", Ae2RequestKind.WITHDRAW_EXISTING, 1)));
        assertEquals(1, env.ledger.reserveCalls);
        assertNull(port.poll("missing"));
        assertNull(port.poll(null));

        FakeAe2Env second = new FakeAe2Env();
        second.openWindow();
        second.setStock(FakeAe2Env.IRON, 5);
        Ae2RequestPort secondPort = second.port();
        secondPort.submit(second.draft("l2", Ae2RequestKind.WITHDRAW_EXISTING, 2));
        second.advance(1);
        secondPort.poll("l2");
        second.advance(1);
        second.ledger.failNextConfirm = true;
        second.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.CONFIRMED, 2,
                "rcpt-1", "", "delivered"));
        Ae2Request failed = secondPort.poll("l2");
        assertEquals(Ae2RequestState.FAILED, failed.state());
        assertEquals(0, failed.confirmed());
        FakeAe2Env.FakeLedger.Entry hold = second.ledger.entry("l2");
        assertEquals(0, hold.confirmed);
        assertEquals("RTS-RES-004", Ae2RequestEvidence.decode(failed.evidence()).code());
        assertEquals("ledgerConfirmRejected", Ae2RequestEvidence.decode(failed.evidence()).detail());
        assertEquals(1, second.transport.dispatchCount("l2"));
        assertTrue(secondPort.receiptsFor("l2").stream().anyMatch(r -> r.action().equals("FAILED")));
        second.advance(1);
        assertEquals(failed, secondPort.poll("l2"), "failed settlement never retries confirm");
        assertEquals(0, hold.confirmed);
    }

    @Test
    void restartOrReloginPollsExistingRequestsAndNeverDispatchesSubmittedIdAgain() {
        FakeAe2Env env = new FakeAe2Env();
        env.openWindow();
        env.setStock(FakeAe2Env.IRON, 10);
        Ae2RequestTracker firstTracker = new Ae2RequestTracker();
        Ae2RequestPort first = env.port(firstTracker);
        first.submit(env.draft("r1", Ae2RequestKind.WITHDRAW_EXISTING, 4));
        env.advance(1);
        Ae2Request firstAwaiting = first.poll("r1");
        assertEquals(Ae2RequestState.AWAITING, firstAwaiting.state());
        assertEquals(1, env.transport.dispatchCount("r1"));
        env.advance(1);
        Ae2Request r2Recorded = first.submit(env.draft("r2", Ae2RequestKind.WITHDRAW_EXISTING, 2));
        assertEquals(Ae2RequestState.RECORDED, r2Recorded.state());
        assertEquals(2, env.ledger.entries.size());
        assertEquals(0, env.transport.dispatchCount("r2"));
        env.advance(1);

        Ae2RequestTracker restored = new Ae2RequestTracker(120L, 2, firstTracker.records());
        Ae2RequestPort second = env.port(restored);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.CONFIRMED, 4,
                "relogin-r1", "", "delivered"));
        Ae2Request r1Confirmed = second.poll("r1");
        assertEquals(Ae2RequestState.CONFIRMED, r1Confirmed.state());
        assertEquals(4, r1Confirmed.confirmed());
        assertEquals(4, env.ledger.entry("r1").confirmed);
        assertEquals(1, env.transport.dispatchCount("r1"), "relogin only polls, never dispatches r1 again");
        assertEquals(1, env.transport.pollCount("r1"));
        Ae2Request r2Awaiting = second.poll("r2");
        assertEquals(Ae2RequestState.AWAITING, r2Awaiting.state());
        assertEquals(1, env.transport.dispatchCount("r2"), "recorded-but-unsent request gets its one dispatch");
        env.advance(1);
        env.transport.pollQueue.add(new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.CONFIRMED, 2,
                "relogin-r2", "", "delivered"));
        Ae2Request r2Confirmed = second.poll("r2");
        assertEquals(Ae2RequestState.CONFIRMED, r2Confirmed.state());
        assertEquals(2, r2Confirmed.confirmed());
        assertEquals(2, env.ledger.entry("r2").confirmed);
        assertEquals(1, env.transport.dispatchCount("r2"));
        assertEquals(2, env.transport.dispatchCount("r1") + env.transport.dispatchCount("r2"));
        assertEquals(2, env.ledger.entries.size());
    }

    @Test
    void reservationLedgerBindingUsesC02SupplyReserveConfirmReleaseAndMarkLost() {
        StubReservationLedger backing = new StubReservationLedger();
        TaskId task = new TaskId(new UUID(0, 77L));
        Ae2RequestPort.SupplyLedger binding = Ae2RequestPort.reservationLedger(backing,
                (orderId, stageId) -> orderId.equals("order-1") && stageId.equals("stage-1") ? task : null,
                canonical -> canonical.equals(FakeAe2Env.IRON.canonical()) ? FakeAe2Env.IRON : null);
        ReservationId first = binding.reserveSupply("req-bind-1", "order-1", "stage-1",
                FakeAe2Env.IRON.canonical(), 5, 10L);
        Reservation reserved = backing.findReservation(first).orElseThrow();
        assertEquals(task, reserved.taskId());
        assertEquals(ReservationKind.SUPPLY, reserved.kind());
        assertEquals(MatchMode.EXACT, backing.lastMatch);
        assertEquals(FakeAe2Env.IRON, reserved.key());
        assertEquals(new ResourceAmount(FakeAe2Env.IRON, 5L, FakeAe2Env.IRON.unit()), backing.lastAmount);
        assertEquals(5L, reserved.reservedAmount());
        assertEquals(0L, reserved.confirmedAmount());
        assertNull(reserved.sourceSlot());
        assertEquals(ReservationState.RESERVED, reserved.state());
        binding.confirmSupply(first, 4, 11L);
        Reservation partial = backing.findReservation(first).orElseThrow();
        assertEquals(4L, partial.confirmedAmount());
        assertEquals(1L, partial.remaining());
        binding.releaseRemaining(first, "rts.exec.ae2.continuation", 12L);
        Reservation settled = backing.findReservation(first).orElseThrow();
        assertEquals(1L, settled.releasedAmount());
        assertEquals(0L, settled.remaining());
        assertEquals("rts.exec.ae2.continuation", backing.lastReason);

        ReservationId second = binding.reserveSupply("req-bind-2", "order-1", "stage-1",
                FakeAe2Env.IRON.canonical(), 3, 13L);
        binding.confirmSupply(second, 1, 14L);
        binding.loseRemaining(second, "rts.exec.ae2.timeout", 15L);
        Reservation lost = backing.findReservation(second).orElseThrow();
        assertEquals(1L, lost.confirmedAmount());
        assertEquals(2L, lost.lostAmount());
        assertEquals(0L, lost.remaining());
        assertEquals("rts.exec.ae2.timeout", backing.lastReason);
        assertEquals(2, backing.reservedCalls);
        assertThrows(RuntimeException.class, () -> binding.reserveSupply("bad-task", "other", "stage",
                FakeAe2Env.IRON.canonical(), 1, 16L));
        assertThrows(RuntimeException.class, () -> binding.reserveSupply("bad-key", "order-1", "stage-1",
                "i:1:other:0:0:", 1, 16L));
    }
}

final class FakeAe2Env {
    static final ItemKey IRON = ItemKey.of("test:iron", 0, "");
    final StorageId storageId = new StorageId("ae2.terminal:test-network");
    final FakeTransport transport = new FakeTransport();
    final FakeLedger ledger = new FakeLedger();
    long tick;
    long revision = 1L;
    String grid = "grid-1";
    String terminalRef = "terminal-1";
    Ae2TerminalReader.TerminalRead terminal;
    Ae2WindowVerifier.WindowFact window;
    Ae2CraftGate.CraftObservation craft =
            Ae2CraftGate.CraftObservation.unconfirmed("craft.source", "RTS-EXEC-017", "craftabilityUnavailable");

    FakeAe2Env() {
        setStock(IRON, 0);
        openWindow();
    }

    void advance(long delta) { tick += delta; }

    void setStock(ItemKey key, long amount) {
        revision++;
        List<StorageEntry> entries = amount <= 0 ? List.of() : List.of(new StorageEntry(new SlotRef(storageId, -1),
                key, amount, key.unit(), 0, Confidence.CONFIRMED, tick));
        StorageSnapshot snapshot = new StorageSnapshot(storageId, tick, revision, Source.AE2_TERMINAL,
                Confidence.CONFIRMED, entries, List.of());
        terminal = new Ae2TerminalReader.TerminalRead(true, true, true, grid, terminalRef, false, true, true,
                true, true, 16L, 25L, snapshot);
    }

    void configure(boolean present, boolean synced, boolean current, boolean permission, boolean inRange,
            boolean power, boolean accessPoint, long stable, long since) {
        terminal = new Ae2TerminalReader.TerminalRead(present, synced, current, grid, terminalRef,
                terminal.gridIdentityAmbiguous(), permission, inRange, power, accessPoint, stable, since,
                terminal.snapshot());
    }

    void setGrid(String value) {
        grid = value;
        terminal = new Ae2TerminalReader.TerminalRead(terminal.terminalPresent(), terminal.fullySynced(),
                terminal.observationCurrent(), value, terminalRef, terminal.gridIdentityAmbiguous(),
                terminal.permissionAllowed(), terminal.inRange(), terminal.powerAvailable(),
                terminal.accessPointReady(), terminal.stableSyncTicks(), terminal.sinceSyncTicks(),
                terminal.snapshot());
    }

    void setTerminalRef(String value) {
        terminalRef = value;
        terminal = new Ae2TerminalReader.TerminalRead(terminal.terminalPresent(), terminal.fullySynced(),
                terminal.observationCurrent(), terminal.gridIdentity(), value, terminal.gridIdentityAmbiguous(),
                terminal.permissionAllowed(), terminal.inRange(), terminal.powerAvailable(),
                terminal.accessPointReady(), terminal.stableSyncTicks(), terminal.sinceSyncTicks(),
                terminal.snapshot());
    }

    void setCraft(boolean confirmed, int craftable) {
        craft = new Ae2CraftGate.CraftObservation(confirmed, craftable, "craft.source", confirmed ? "" : "RTS-EXEC-017",
                confirmed ? "craftableObserved" : "craftableUnavailable");
    }

    void openWindow() { window = Ae2WindowVerifier.WindowFact.open("win-1", terminalRef, tick); }
    void interruptWindow() { window = Ae2WindowVerifier.WindowFact.interrupted(terminalRef, tick); }

    Ae2TerminalReader reader() { return new Ae2TerminalReader((request, at) -> terminal, (request, at) -> craft); }
    Ae2WindowVerifier windowVerifier() { return new Ae2WindowVerifier((request, at) -> window); }
    Ae2RequestPort port() { return port(new Ae2RequestTracker()); }

    Ae2RequestPort port(Ae2RequestTracker tracker) {
        return new Ae2RequestPort(() -> tick, reader(), windowVerifier(), transport, ledger, tracker);
    }

    Ae2Request draft(String id, Ae2RequestKind kind, int requested) {
        return draft(id, kind, requested, null);
    }

    Ae2Request draft(String id, Ae2RequestKind kind, int requested, String continuationOf) {
        return new Ae2Request(id, "order-1", "stage-1", continuationOf, kind, "grid-1", "terminal-1",
                IRON.canonical(), requested, 0, Ae2RequestState.DRAFT, 0L, "draft");
    }

    static final class FakeTransport implements Ae2RequestPort.Transport {
        final Map<String, Integer> dispatches = new LinkedHashMap<>();
        final Map<String, Integer> polls = new LinkedHashMap<>();
        final Deque<Ae2RequestPort.Dispatch> dispatchQueue = new ArrayDeque<>();
        final Deque<Ae2RequestPort.PollResult> pollQueue = new ArrayDeque<>();
        final List<Ae2Request> sent = new ArrayList<>();
        int pollCalls;
        int receiptSequence;

        @Override public Ae2RequestPort.Dispatch dispatch(Ae2Request request, long tick) {
            dispatches.merge(request.requestId(), 1, Integer::sum);
            sent.add(request);
            if (!dispatchQueue.isEmpty()) return dispatchQueue.poll();
            return new Ae2RequestPort.Dispatch(Ae2RequestPort.DispatchOutcome.ACCEPTED,
                    "dispatch-" + request.requestId(), "", "accepted");
        }

        @Override public Ae2RequestPort.PollResult poll(Ae2Request request, long tick) {
            polls.merge(request.requestId(), 1, Integer::sum);
            pollCalls++;
            if (!pollQueue.isEmpty()) return pollQueue.poll();
            return new Ae2RequestPort.PollResult(Ae2RequestPort.PollOutcome.AWAITING, 0, "", "", "pending");
        }

        int dispatchCount(String requestId) { return dispatches.getOrDefault(requestId, 0); }
        int pollCount(String requestId) { return polls.getOrDefault(requestId, 0); }
    }

    static final class FakeLedger implements Ae2RequestPort.SupplyLedger {
        static final class Entry {
            final ReservationId id;
            final String requestId, orderId, stageId, key;
            final int amount;
            int confirmed, released, lost;
            String lastReason = "";
            Entry(ReservationId id, String requestId, String orderId, String stageId, String key, int amount) {
                this.id = id; this.requestId = requestId; this.orderId = orderId; this.stageId = stageId;
                this.key = key; this.amount = amount;
            }
        }

        final LinkedHashMap<ReservationId, Entry> entriesById = new LinkedHashMap<>();
        final List<Entry> entries = new ArrayList<>();
        final List<String> reasons = new ArrayList<>();
        int reserveCalls, confirmCalls, releaseCalls, loseCalls;
        int sequence;
        boolean failNextReserve, failNextConfirm;

        int remaining(Entry entry) { return entry.amount - entry.confirmed - entry.released - entry.lost; }

        Entry entry(String requestId) {
            return entries.stream().filter(e -> e.requestId.equals(requestId)).reduce((a, b) -> b).orElseThrow();
        }

        @Override public ReservationId reserveSupply(String requestId, String orderId, String stageId, String key,
                int amount, long tick) {
            reserveCalls++;
            if (failNextReserve) {
                failNextReserve = false;
                throw new ReservationDeniedException("RTS-RES-004", "test.ledgerReserveDenied");
            }
            ReservationId id = new ReservationId(new UUID(0, ++sequence));
            Entry entry = new Entry(id, requestId, orderId, stageId, key, amount);
            entriesById.put(id, entry);
            entries.add(entry);
            return id;
        }

        @Override public void confirmSupply(ReservationId reservationId, int amount, long tick) {
            Entry entry = Objects.requireNonNull(entriesById.get(reservationId), "reservation");
            if (failNextConfirm) {
                failNextConfirm = false;
                throw new ReservationDeniedException("RTS-RES-004", "test.ledgerConfirmDenied");
            }
            if (amount <= 0 || amount > remaining(entry)) throw new IllegalArgumentException("bad confirm amount");
            confirmCalls++;
            entry.confirmed += amount;
        }

        @Override public void releaseRemaining(ReservationId reservationId, String reasonKey, long tick) {
            Entry entry = Objects.requireNonNull(entriesById.get(reservationId), "reservation");
            int remaining = remaining(entry);
            releaseCalls++;
            entry.released += remaining;
            entry.lastReason = reasonKey;
            reasons.add(reasonKey);
        }

        @Override public void loseRemaining(ReservationId reservationId, String reasonKey, long tick) {
            Entry entry = Objects.requireNonNull(entriesById.get(reservationId), "reservation");
            int remaining = remaining(entry);
            loseCalls++;
            entry.lost += remaining;
            entry.lastReason = reasonKey;
            reasons.add(reasonKey);
        }
    }
}

final class StubReservationLedger implements ReservationLedger {
    final Map<ReservationId, Reservation> reservations = new LinkedHashMap<>();
    int reservedCalls;
    MatchMode lastMatch;
    ResourceAmount lastAmount;
    String lastReason = "";
    long sequence;

    @Override public Reservation reserve(ReservationRequest request, long tick) {
        reservedCalls++;
        lastMatch = request.match();
        lastAmount = request.amount();
        ReservationId id = new ReservationId(new UUID(0, ++sequence));
        Reservation value = new Reservation(id, request.taskId(), request.kind(), request.amount().key(),
                request.amount().amount(), 0L, 0L, 0L, 0L, ReservationState.RESERVED, request.sourceSlot(),
                tick, request.ttlTicks() == 0L ? 0L : tick + request.ttlTicks());
        reservations.put(id, value);
        return value;
    }

    private Reservation replace(ReservationId id, long loaded, long confirmed, long released, long lost,
            ReservationState state, long tick) {
        Reservation current = reservations.get(id);
        if (current == null) throw new IllegalStateException("missing reservation");
        Reservation next = new Reservation(id, current.taskId(), current.kind(), current.key(),
                current.reservedAmount(), loaded, confirmed, released, lost, state, current.sourceSlot(),
                tick, current.expiresAtTick());
        reservations.put(id, next);
        return next;
    }

    @Override public Reservation confirm(ReservationId id, long amount, long tick) {
        Reservation current = reservations.get(id);
        long remaining = current.remaining() - amount;
        return replace(id, current.loadedAmount(), current.confirmedAmount() + amount, current.releasedAmount(),
                current.lostAmount(), remaining == 0L ? ReservationState.CONFIRMED : ReservationState.RESERVED, tick);
    }

    @Override public Reservation release(ReservationId id, long amount, String reasonKey, long tick) {
        Reservation current = reservations.get(id);
        lastReason = reasonKey;
        long remaining = current.remaining() - amount;
        return replace(id, current.loadedAmount(), current.confirmedAmount(), current.releasedAmount() + amount,
                current.lostAmount(), remaining == 0L ? ReservationState.RELEASED : ReservationState.RESERVED, tick);
    }

    @Override public Reservation markLost(ReservationId id, long amount, String reasonKey, long tick) {
        Reservation current = reservations.get(id);
        lastReason = reasonKey;
        long remaining = current.remaining() - amount;
        return replace(id, current.loadedAmount(), current.confirmedAmount(), current.releasedAmount(),
                current.lostAmount() + amount, remaining == 0L ? ReservationState.LOST : ReservationState.RESERVED, tick);
    }

    @Override public Optional<Reservation> findReservation(ReservationId id) {
        return Optional.ofNullable(reservations.get(id));
    }

    @Override public Reservation markLoaded(ReservationId id, long amount, long tick) {
        throw new UnsupportedOperationException("stub");
    }
    @Override public long available(ResourceKey key, MatchMode match, long tick) {
        throw new UnsupportedOperationException("stub");
    }
    @Override public List<Reservation> reservations(TaskId taskId) { return List.of(); }
    @Override public void noteInFlight(InstructionId instructionId, ResourceKey key, long amount, long tick) {
        throw new UnsupportedOperationException("stub");
    }
    @Override public void clearInFlight(InstructionId instructionId, long tick) {
        throw new UnsupportedOperationException("stub");
    }
    @Override public SupplyClaim createClaim(TaskId parent, TaskId child, ResourceKey key, long amount, long tick) {
        throw new UnsupportedOperationException("stub");
    }
    @Override public SupplyClaim deliverClaim(ReservationId id, long amount, StorageId storageId, long tick) {
        throw new UnsupportedOperationException("stub");
    }
    @Override public SupplyClaim consumeClaim(ReservationId id, long amount, long tick) {
        throw new UnsupportedOperationException("stub");
    }
    @Override public SupplyClaim releaseClaim(ReservationId id, long amount, String reasonKey, long tick) {
        throw new UnsupportedOperationException("stub");
    }
    @Override public SupplyClaim loseClaim(ReservationId id, long amount, String reasonKey, long tick) {
        throw new UnsupportedOperationException("stub");
    }
    @Override public Optional<SupplyClaim> findClaim(ReservationId id) { return Optional.empty(); }
    @Override public List<SupplyClaim> claimsOfParent(TaskId parent) { return List.of(); }
    @Override public void observe(StorageSnapshot snapshot) { }
    @Override public void rebuild(long tick) { }
}
