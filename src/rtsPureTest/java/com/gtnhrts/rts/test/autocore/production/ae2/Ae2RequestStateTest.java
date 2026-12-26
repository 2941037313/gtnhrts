package com.gtnhrts.rts.test.autocore.production.ae2;

import static com.gtnhrts.rts.test.autocore.production.ae2.Ae2EmptyNetworkTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.Ae2Request;
import com.gtnhrts.rts.api.plan.Ae2RequestKind;
import com.gtnhrts.rts.api.plan.Ae2RequestState;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.autocore.production.ae2.Ae2RequestTracker;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class Ae2RequestStateTest {
    private static Ae2Request recorded(String id, int requested) {
        Ae2RequestTracker tracker = new Ae2RequestTracker();
        return tracker.record(draft(id, Ae2RequestKind.WITHDRAW_EXISTING, requested));
    }

    @Test
    void recordedRequestIsImmutableAndSameIdIsNeverRecordedTwice() {
        Ae2RequestTracker tracker = new Ae2RequestTracker();
        Ae2Request draft = draft("req-1", Ae2RequestKind.CRAFT_REQUEST, 5);
        Ae2Request recorded = tracker.record(draft);
        assertEquals(Ae2RequestState.RECORDED, recorded.state());
        assertEquals(0, recorded.confirmed());
        assertEquals(0L, recorded.submittedTick());
        assertEquals(5, recorded.requested());
        assertEquals("draft", recorded.evidence());
        assertEquals(Ae2RequestState.DRAFT, draft.state());
        assertSame(recorded, tracker.record(draft), "duplicate DRAFT id returns original record");
        assertSame(recorded, tracker.record(request("req-1", Ae2RequestKind.CRAFT_REQUEST,
                Ae2RequestState.DRAFT, 99, 0, 0L)), "duplicate id cannot replace payload");
        assertEquals(1, tracker.records().size());
        Ae2Request submitted = tracker.beginSubmit("req-1", 10L, "submitted");
        assertEquals(Ae2RequestState.SUBMITTED, submitted.state());
        assertEquals(10L, submitted.submittedTick());
        assertSame(submitted, tracker.record(draft), "re-submit of known id returns current state, not a new DRAFT");
        assertEquals(Ae2RequestState.SUBMITTED, tracker.record(draft).state());
        assertThrows(IllegalStateException.class, () -> tracker.beginSubmit("req-1", 11L, "again"));
        assertThrows(UnsupportedOperationException.class, () -> tracker.records().clear());
        assertEquals(Optional.empty(), tracker.find(null));
        assertEquals(Optional.empty(), tracker.find("missing"));
    }

    @Test
    void stateTimelineOnlyCountsConfirmedAndPartialReceipts() {
        Ae2RequestTracker tracker = new Ae2RequestTracker();
        tracker.record(draft("req-10", Ae2RequestKind.WITHDRAW_EXISTING, 10));
        tracker.beginSubmit("req-10", 5L, "submitted");
        Ae2Request awaiting = tracker.markAwaiting("req-10", 6L, "awaiting");
        assertEquals(Ae2RequestState.AWAITING, awaiting.state());
        Ae2Request unconfirmed = tracker.applyReceipt("req-10", ReceiptStatus.UNCONFIRMED, 7, 7L, "unconfirmed");
        assertEquals(Ae2RequestState.AWAITING, unconfirmed.state());
        assertEquals(0, unconfirmed.confirmed());
        Ae2Request stale = tracker.applyReceipt("req-10", ReceiptStatus.STALE, 8, 8L, "stale");
        assertEquals(0, stale.confirmed());
        assertEquals(Ae2RequestState.AWAITING, stale.state());
        Ae2Request partial = tracker.applyReceipt("req-10", ReceiptStatus.PARTIAL, 4, 9L, "partial-4");
        assertEquals(Ae2RequestState.PARTIAL, partial.state());
        assertEquals(4, partial.confirmed());
        assertEquals(10, partial.requested());
        assertEquals(5L, partial.submittedTick());
        assertThrows(IllegalStateException.class,
                () -> tracker.applyReceipt("req-10", ReceiptStatus.CONFIRMED, 10, 10L, "too-late"));
        assertThrows(IllegalStateException.class, () -> tracker.beginSubmit("req-10", 10L, "again"));

        tracker.record(draft("req-full", Ae2RequestKind.CRAFT_REQUEST, 3));
        tracker.beginSubmit("req-full", 1L, "submitted");
        tracker.markAwaiting("req-full", 2L, "awaiting");
        Ae2Request confirmed = tracker.applyReceipt("req-full", ReceiptStatus.CONFIRMED, 3, 3L, "confirmed-3");
        assertEquals(Ae2RequestState.CONFIRMED, confirmed.state());
        assertEquals(3, confirmed.confirmed());
        assertEquals(Ae2RequestState.CONFIRMED, tracker.fail("req-full", Ae2RequestState.FAILED, 4L, "x").state(),
                "terminal state is never downgraded");
    }

    @Test
    void invalidOrContradictoryReceiptsNeverIncreaseConfirmed() {
        Ae2RequestTracker tracker = new Ae2RequestTracker();
        tracker.record(draft("req-10", Ae2RequestKind.WITHDRAW_EXISTING, 10));
        tracker.beginSubmit("req-10", 1L, "s");
        tracker.markAwaiting("req-10", 1L, "a");
        assertThrows(IllegalArgumentException.class,
                () -> tracker.applyReceipt("req-10", ReceiptStatus.CONFIRMED, 9, 1L, "bad"));
        assertThrows(IllegalArgumentException.class,
                () -> tracker.applyReceipt("req-10", ReceiptStatus.PARTIAL, 10, 1L, "bad"));
        assertThrows(IllegalArgumentException.class,
                () -> tracker.applyReceipt("req-10", ReceiptStatus.PARTIAL, 0, 1L, "bad"));
        assertEquals(0, tracker.find("req-10").orElseThrow().confirmed());
        assertEquals(Ae2RequestState.AWAITING, tracker.find("req-10").orElseThrow().state());

        Ae2Request restoredAwaiting = new Ae2Request("req-restored", "order-1", "stage-1", null,
                Ae2RequestKind.WITHDRAW_EXISTING, "grid-1", "terminal-1", IRON.canonical(), 10, 3,
                Ae2RequestState.AWAITING, 5L, "seed");
        Ae2RequestTracker restored = new Ae2RequestTracker(120L, 2, List.of(restoredAwaiting));
        assertThrows(IllegalArgumentException.class,
                () -> restored.applyReceipt("req-restored", ReceiptStatus.PARTIAL, 2, 6L, "decrease"));
        assertThrows(IllegalArgumentException.class,
                () -> restored.applyReceipt("req-restored", ReceiptStatus.UNCONFIRMED, 11, 6L, "oob"));
        assertEquals(3, restored.find("req-restored").orElseThrow().confirmed());
        Ae2Request progressed = restored.applyReceipt("req-restored", ReceiptStatus.PARTIAL, 6, 7L, "partial-6");
        assertEquals(6, progressed.confirmed());
        assertEquals(Ae2RequestState.PARTIAL, progressed.state());

        Ae2Request failedState = request("req-fail", Ae2RequestKind.WITHDRAW_EXISTING, Ae2RequestState.AWAITING, 10, 2, 5L);
        Ae2RequestTracker failedTracker = new Ae2RequestTracker(120L, 2, List.of(failedState));
        Ae2Request failed = failedTracker.applyReceipt("req-fail", ReceiptStatus.FAILED, 10, 6L, "failed");
        assertEquals(Ae2RequestState.FAILED, failed.state());
        assertEquals(2, failed.confirmed(), "FAILED receipt never counts the observed amount");
        assertThrows(IllegalStateException.class, () -> failedTracker.applyReceipt("req-fail",
                ReceiptStatus.CONFIRMED, 10, 7L, "after-failure"));
    }

    @Test
    void timeoutIsMeasuredFromSubmittedTickAt120AndKeepsConfirmedAmount() {
        Ae2Request restoredAwaiting = new Ae2Request("req-timeout", "order-1", "stage-1", null,
                Ae2RequestKind.WITHDRAW_EXISTING, "grid-1", "terminal-1", IRON.canonical(), 10, 4,
                Ae2RequestState.AWAITING, 5L, "seed");
        Ae2RequestTracker tracker = new Ae2RequestTracker(120L, 2, List.of(restoredAwaiting));
        assertFalse(tracker.timeoutDue("req-timeout", 124L));
        assertTrue(tracker.timeoutDue("req-timeout", 125L));
        assertTrue(tracker.timeoutDue("req-timeout", 990L));
        Ae2Request failed = tracker.fail("req-timeout", Ae2RequestState.STORAGE_UNAVAILABLE, 125L, "timeout");
        assertEquals(Ae2RequestState.STORAGE_UNAVAILABLE, failed.state());
        assertEquals(4, failed.confirmed(), "timeout retains only already confirmed amount");
        assertEquals(5L, failed.submittedTick());
        assertFalse(tracker.timeoutDue("req-timeout", 126L));

        Ae2Request partial = request("req-partial", Ae2RequestKind.WITHDRAW_EXISTING, Ae2RequestState.PARTIAL, 10, 4, 5L);
        Ae2RequestTracker partialTracker = new Ae2RequestTracker(120L, 2, List.of(partial));
        assertFalse(partialTracker.timeoutDue("req-partial", 1000L), "PARTIAL is terminal for this request");
        assertThrows(IllegalArgumentException.class,
                () -> new Ae2RequestTracker(0L, 2));
        assertThrows(IllegalArgumentException.class,
                () -> new Ae2RequestTracker(120L, 0));
        assertThrows(IllegalArgumentException.class,
                () -> new Ae2RequestTracker(120L, 2, List.of(draft("d", Ae2RequestKind.CRAFT_REQUEST, 1))));
    }

    @Test
    void secondConsecutiveWindowInterruptFailsAndPendingOrProgressResetsStreak() {
        Ae2RequestTracker tracker = new Ae2RequestTracker();
        tracker.record(draft("req-win", Ae2RequestKind.WITHDRAW_EXISTING, 10));
        tracker.beginSubmit("req-win", 1L, "submitted");
        tracker.markAwaiting("req-win", 2L, "awaiting");
        Ae2Request first = tracker.markWindowInterrupted("req-win", 3L, "window-1");
        assertEquals(Ae2RequestState.WINDOW_INTERRUPTED, first.state());
        assertEquals(1, tracker.interruptions("req-win"));
        assertEquals(0, first.confirmed());
        Ae2Request pending = tracker.notePending("req-win", 4L, "window-open-again");
        assertEquals(Ae2RequestState.AWAITING, pending.state());
        assertEquals(0, tracker.interruptions("req-win"), "a normal pending poll clears the consecutive streak");
        Ae2Request again = tracker.markWindowInterrupted("req-win", 5L, "window-2");
        assertEquals(Ae2RequestState.WINDOW_INTERRUPTED, again.state());
        assertEquals(1, tracker.interruptions("req-win"));
        Ae2Request limited = tracker.markWindowInterrupted("req-win", 6L, "window-3");
        assertEquals(Ae2RequestState.FAILED, limited.state());
        assertEquals(2, tracker.interruptions("req-win"));
        assertEquals(0, limited.confirmed());
        assertThrows(IllegalStateException.class, () -> tracker.markWindowInterrupted("req-win", 7L, "after"));
        assertThrows(IllegalStateException.class, () -> tracker.applyReceipt("req-win",
                ReceiptStatus.CONFIRMED, 10, 7L, "after-failed"));

        Ae2Request restoredWindow = request("req-recovered", Ae2RequestKind.WITHDRAW_EXISTING,
                Ae2RequestState.WINDOW_INTERRUPTED, 10, 0, 1L);
        Ae2RequestTracker recovered = new Ae2RequestTracker(120L, 2, List.of(restoredWindow));
        Ae2Request confirmed = recovered.applyReceipt("req-recovered", ReceiptStatus.CONFIRMED, 10, 2L, "delivered");
        assertEquals(Ae2RequestState.CONFIRMED, confirmed.state());
        assertEquals(0, recovered.interruptions("req-recovered"));

        Ae2Request windowFromSubmitted = request("req-submitted", Ae2RequestKind.WITHDRAW_EXISTING,
                Ae2RequestState.SUBMITTED, 2, 0, 4L);
        Ae2RequestTracker submitted = new Ae2RequestTracker(120L, 2, List.of(windowFromSubmitted));
        Ae2Request interrupted = submitted.markWindowInterrupted("req-submitted", 5L, "window");
        assertEquals(Ae2RequestState.WINDOW_INTERRUPTED, interrupted.state());
        assertTrue(submitted.timeoutDue("req-submitted", 124L));
    }

    @Test
    void explicitFailuresAreValidatedAndIdempotentOnTerminalStates() {
        Ae2RequestTracker tracker = new Ae2RequestTracker();
        tracker.record(draft("req-deny", Ae2RequestKind.CRAFT_REQUEST, 2));
        Ae2Request denied = tracker.fail("req-deny", Ae2RequestState.PERMISSION_DENIED, 1L, "denied");
        assertEquals(Ae2RequestState.PERMISSION_DENIED, denied.state());
        assertEquals(0, denied.confirmed());
        assertSame(denied, tracker.fail("req-deny", Ae2RequestState.FAILED, 2L, "other"));
        assertThrows(IllegalArgumentException.class,
                () -> tracker.fail("req-deny", Ae2RequestState.CONFIRMED, 3L, "bad-target"));
        assertThrows(IllegalArgumentException.class, () -> tracker.fail("missing", Ae2RequestState.FAILED, 1L, "x"));
        assertThrows(IllegalArgumentException.class,
                () -> tracker.record(request("bad", Ae2RequestKind.WITHDRAW_EXISTING, Ae2RequestState.AWAITING, 1, 0, 0L)));
        assertThrows(IllegalArgumentException.class,
                () -> tracker.record(draft("zero", Ae2RequestKind.WITHDRAW_EXISTING, 0)));
        assertThrows(IllegalStateException.class, () -> tracker.markAwaiting("req-deny", 1L, "no"));
        assertThrows(IllegalStateException.class, () -> tracker.applyReceipt("req-deny",
                ReceiptStatus.CONFIRMED, 2, 1L, "no"));
        assertEquals(Optional.of(denied), tracker.find("req-deny"));
        assertThrows(IllegalArgumentException.class, () -> tracker.interruptions("missing"));
        assertThrows(IllegalArgumentException.class, () -> new Ae2RequestTracker(120L, 2,
                List.of(denied, denied)), "restored duplicates rejected");
    }
}
