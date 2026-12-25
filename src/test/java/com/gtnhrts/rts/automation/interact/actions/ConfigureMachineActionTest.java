package com.gtnhrts.rts.automation.interact.actions;

import static com.gtnhrts.rts.automation.interact.actions.ActionHandlerContractTest.*;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

final class ConfigureMachineActionTest {
    private static Fixture fixture(String clickKind, String expectedToken, int expectedCount) {
        Fixture f = new Fixture();
        f.interaction.register();
        return f.withConfigureArgs(null, clickKind, expectedToken, expectedCount);
    }

    private static Instruction configure(Fixture f) {
        return f.instruction("automation.configure", f.cfgArgs);
    }

    private static InstructionResult openThenTick(ActionInstructionHandler h, Fixture f, Instruction ins) {
        assertEquals(InstructionStatus.RUN, h.begin(f, ins).status());
        InstructionResult opening = h.tick(f);
        assertEquals(InstructionStatus.RUN, opening.status(), String.valueOf(opening.code()));
        h.tick(f); // click/terminal transition; early validation failures may already be terminal here
        return h.tick(f);
    }

    @Test
    void acceptedQuickMoveIsSentOnceThenReadbackAndClosedNormally() {
        Fixture f = fixture("QUICK_MOVE", "test:wand", 1);
        ActionInstructionHandler h = f.rawHandler("automation.configure");
        Instruction ins = configure(f);
        assertEquals(InstructionStatus.RUN, h.begin(f, ins).status());
        assertEquals(InstructionStatus.RUN, h.tick(f).status());
        assertEquals(1, f.interaction.openCalls);
        assertEquals(0, f.interaction.clickCalls);
        assertEquals(InstructionStatus.RUN, h.tick(f).status());
        InstructionResult done = h.tick(f);
        assertEquals(InstructionStatus.COMPLETED, done.status(), String.valueOf(done.code()));
        assertEquals("", done.code());
        assertEquals(1, f.interaction.openCalls);
        assertEquals(1, f.interaction.clickCalls);
        assertEquals(1, f.interaction.closeCalls);
        assertEquals(List.of(CloseReason.NORMAL), f.interaction.closes);
        assertEquals(List.of(IID.canonical() + "#cfg"), f.interaction.ops);
        assertEquals("42", done.evidence().get("window_id"));
        assertEquals("test:wand|1", done.evidence().get("slot_before"));
        assertEquals("test:changed|0", done.evidence().get("slot_after"));
        assertEquals("1", done.evidence().get("accepted_count"));
        assertEquals("CLOSED", done.evidence().get("close_status"));
        assertEquals("ACCEPTED", done.evidence().get("click_status"));
        assertEquals(InstructionStatus.COMPLETED, h.tick(f).status());
        assertEquals(1, f.interaction.clickCalls, "old opId is never resubmitted");
        InstructionResult duplicate = h.begin(f, ins);
        assertEquals(InstructionStatus.FAILED, duplicate.status());
        assertEquals(ActionCodes.INT_REUSED_OP, duplicate.code());
        assertEquals(1, f.interaction.clickCalls);
    }

    @Test
    void pickupLeavingCursorItemsReportsPartialCursorPendingWithoutCloseDropOrReplay() {
        Fixture f = fixture("PICKUP", "test:wand", 1);
        ActionInstructionHandler h = f.rawHandler("automation.configure");
        InstructionResult pending = openThenTick(h, f, configure(f));
        assertEquals(InstructionStatus.PARTIAL, pending.status(), String.valueOf(pending.code()));
        assertEquals(ActionCodes.INT_CURSOR, pending.code());
        assertEquals("true", pending.evidence().get("CURSOR_PENDING"));
        assertEquals("test:wand|1", pending.evidence().get("cursor_after"));
        assertEquals("0", pending.evidence().get("slot_after").split("\\|")[1]);
        assertEquals(1, f.interaction.clickCalls);
        assertEquals(1, f.interaction.abortCalls);
        assertEquals(0, f.interaction.closeCalls, "cursor-held item is never dropped by closing");
        assertEquals(InstructionStatus.PARTIAL, h.tick(f).status());
        assertEquals(1, f.interaction.clickCalls, "cursor pending is terminal and not replayed");
    }

    @Test
    void preexistingCursorOrSlotMismatchNeverClicksAndDoesNotDrop() {
        Fixture f = fixture("QUICK_MOVE", "test:wand", 1);
        f.interaction.cursor = new CursorView("test:held", 2);
        InstructionResult pending = openThenTick(f.rawHandler("automation.configure"), f, configure(f));
        assertEquals(InstructionStatus.PARTIAL, pending.status());
        assertEquals(ActionCodes.INT_CURSOR, pending.code());
        assertEquals("test:held|2", pending.evidence().get("cursor_before"));
        assertEquals(0, f.interaction.clickCalls);
        assertEquals(0, f.interaction.closeCalls);
        assertEquals(1, f.interaction.abortCalls);

        Fixture wrong = fixture("QUICK_MOVE", "test:other", 2);
        InstructionResult rejected = openThenTick(wrong.rawHandler("automation.configure"), wrong, configure(wrong));
        assertEquals(InstructionStatus.FAILED, rejected.status());
        assertEquals(ActionCodes.TARGET_CHANGED, rejected.code());
        assertEquals(0, wrong.interaction.clickCalls);
        assertEquals(1, wrong.interaction.closeCalls);
        assertEquals(List.of(CloseReason.NORMAL), wrong.interaction.closes);
    }

    @Test
    void acceptedPartialRejectedAndTimeoutReceiptsAreNeverReplayedAsSuccess() {
        Fixture partial = fixture("QUICK_MOVE", "test:wand", 1);
        partial.interaction.clickStatus = ClickStatus.PARTIAL;
        partial.interaction.acceptedCount = 1;
        partial.interaction.mutateOnClick = false;
        InstructionResult part = openThenTick(partial.rawHandler("automation.configure"), partial, configure(partial));
        assertEquals(InstructionStatus.PARTIAL, part.status(), String.valueOf(part.code()));
        assertEquals("", part.code());
        assertEquals("1", part.evidence().get("accepted_count"));
        assertEquals("PARTIAL", part.evidence().get("click_status"));

        Fixture rejected = fixture("QUICK_MOVE", "test:wand", 1);
        rejected.interaction.clickStatus = ClickStatus.REJECTED;
        rejected.interaction.acceptedCount = 0;
        rejected.interaction.mutateOnClick = false;
        InstructionResult no = openThenTick(rejected.rawHandler("automation.configure"), rejected, configure(rejected));
        assertEquals(InstructionStatus.FAILED, no.status());
        assertEquals(ActionCodes.REJECTED, no.code());
        assertEquals("REJECTED", no.evidence().get("click_status"));
        assertEquals(1, rejected.interaction.clickCalls);
        assertEquals(1, rejected.interaction.closeCalls);
        assertEquals(InstructionStatus.FAILED, rejected.rawHandler("automation.configure").tick(rejected).status());
        assertEquals(1, rejected.interaction.clickCalls);

        for (ClickStatus status : new ClickStatus[]{ClickStatus.TIMEOUT, ClickStatus.UNKNOWN, ClickStatus.NOT_SENT}) {
            Fixture uncertain = fixture("QUICK_MOVE", "test:wand", 1);
            uncertain.interaction.clickStatus = status;
            uncertain.interaction.acceptedCount = 0;
            uncertain.interaction.mutateOnClick = false;
            InstructionResult result = openThenTick(uncertain.rawHandler("automation.configure"), uncertain,
                    configure(uncertain));
            assertTrue(result.status() == InstructionStatus.UNCERTAIN
                    || result.status() == InstructionStatus.FAILED, status.name());
            assertFalse(result.code().isEmpty(), status.name());
            assertEquals(1, uncertain.interaction.clickCalls, status.name());
            assertEquals(status == ClickStatus.NOT_SENT ? 1 : 0, uncertain.interaction.closeCalls,
                    "no-click-sent can close safely; uncertain sent click window is not dropped/closed");
            InstructionResult again = uncertain.rawHandler("automation.configure").tick(uncertain);
            assertEquals(result.status(), again.status());
            assertEquals(1, uncertain.interaction.clickCalls, "unknown/timeout opId is never replayed");
        }
    }

    @Test
    void acceptedReceiptWithUnchangedReadbackOrCursorPendingIsUncertainNotSuccess() {
        Fixture unchanged = fixture("QUICK_MOVE", "test:wand", 1);
        unchanged.interaction.mutateOnClick = false;
        InstructionResult result = openThenTick(unchanged.rawHandler("automation.configure"), unchanged,
                configure(unchanged));
        assertEquals(InstructionStatus.UNCERTAIN, result.status(), String.valueOf(result.code()));
        assertEquals(ActionCodes.UNCONFIRMED, result.code());
        assertEquals("forbidden", unchanged.rawHandler("automation.configure").tick(unchanged)
                .evidence().get("replay"));
        assertEquals(1, unchanged.interaction.clickCalls);

        Fixture cursor = fixture("QUICK_MOVE", "test:wand", 1);
        cursor.interaction.clickStatus = ClickStatus.ACCEPTED;
        cursor.input.onSend = null;
        // Simulate a server cursor leftover despite an otherwise accepted click receipt.
        cursor.registry.put(com.gtnhrts.rts.api.interact.InteractionPort.class,
                new DelegatingAcceptedCursor(cursor.interaction));
        InstructionResult pending = openThenTick(cursor.rawHandler("automation.configure"), cursor, configure(cursor));
        assertEquals(InstructionStatus.PARTIAL, pending.status(), String.valueOf(pending.code()));
        assertEquals(ActionCodes.INT_CURSOR, pending.code());
        assertEquals(0, cursor.interaction.closeCalls);
    }

    @Test
    void predictedUnsyncedWrongWindowAndNoSnapshotFailBeforeClick() {
        Fixture predicted = fixture("QUICK_MOVE", "test:wand", 1);
        predicted.interaction.windowId = 0;
        InstructionResult p = openThenTick(predicted.rawHandler("automation.configure"), predicted, configure(predicted));
        assertEquals(InstructionStatus.FAILED, p.status());
        assertEquals(ActionCodes.INT_STALE, p.code());
        assertEquals(0, predicted.interaction.clickCalls);

        Fixture unsynced = fixture("QUICK_MOVE", "test:wand", 1);
        unsynced.interaction.synced = false;
        InstructionResult u = openThenTick(unsynced.rawHandler("automation.configure"), unsynced, configure(unsynced));
        assertEquals(ActionCodes.INT_STALE, u.code());
        assertEquals(0, unsynced.interaction.clickCalls);

        Fixture wrongContainer = fixture("QUICK_MOVE", "test:wand", 1);
        wrongContainer.interaction.containerType = "test:otherContainer";
        InstructionResult wc = openThenTick(wrongContainer.rawHandler("automation.configure"), wrongContainer, configure(wrongContainer));
        assertEquals(InstructionStatus.FAILED, wc.status());
        assertEquals(ActionCodes.INT_WINDOW, wc.code());
        assertEquals(0, wrongContainer.interaction.clickCalls);

        Fixture wrongId = fixture("QUICK_MOVE", "test:wand", 1);
        ActionInstructionHandler h = wrongId.rawHandler("automation.configure");
        Instruction ins = configure(wrongId);
        assertEquals(InstructionStatus.RUN, h.begin(wrongId, ins).status());
        assertEquals(InstructionStatus.RUN, h.tick(wrongId).status());
        wrongId.interaction.snapshotIdentity = new WindowIdentity(
                new com.gtnhrts.rts.api.world.WorldPos(0, ActionHandlerContractTest.TARGET),
                "test:container", 99, 10L, 3, "digest");
        InstructionResult wi = h.tick(wrongId);
        assertEquals(InstructionStatus.FAILED, wi.status());
        assertEquals(ActionCodes.INT_SLOT, wi.code());
        assertEquals(0, wrongId.interaction.clickCalls);

        Fixture absent = fixture("QUICK_MOVE", "test:wand", 1);
        absent.interaction.readNull = true;
        InstructionResult nr = openThenTick(absent.rawHandler("automation.configure"), absent, configure(absent));
        assertEquals(InstructionStatus.FAILED, nr.status());
        assertEquals(ActionCodes.INT_STALE, nr.code());
        assertEquals(0, absent.interaction.clickCalls);
    }

    @Test
    void reconcileNeverOpensClicksClosesOrResendsOnFreshOrReadOnlyContext() {
        Fixture live = fixture("QUICK_MOVE", "test:wand", 1);
        ActionInstructionHandler h = live.rawHandler("automation.configure");
        Instruction ins = configure(live);
        assertEquals(InstructionStatus.RUN, h.begin(live, ins).status());
        assertEquals(InstructionStatus.RUN, h.tick(live).status());
        int opens = live.interaction.openCalls;
        int clicks = live.interaction.clickCalls;
        int closes = live.interaction.closeCalls;
        int aborts = live.interaction.abortCalls;
        int reads = live.interaction.readCalls;
        InstructionResult reconciled = h.reconcile(live, ins);
        assertEquals(InstructionStatus.UNCERTAIN, reconciled.status());
        assertEquals(opens, live.interaction.openCalls);
        assertEquals(clicks, live.interaction.clickCalls);
        assertEquals(closes, live.interaction.closeCalls);
        assertEquals(aborts, live.interaction.abortCalls);
        assertTrue(live.interaction.readCalls >= reads, "only existing session read is allowed");

        Fixture fresh = fixture("QUICK_MOVE", "test:wand", 1);
        InstructionResult lost = fresh.rawHandler("automation.configure").reconcile(fresh, configure(fresh));
        assertEquals(InstructionStatus.UNCERTAIN, lost.status());
        assertEquals(ActionCodes.UNCONFIRMED, lost.code());
        assertEquals(0, fresh.interaction.openCalls);
        assertEquals(0, fresh.interaction.clickCalls);
        assertEquals(0, fresh.interaction.closeCalls);
        assertEquals(0, fresh.interaction.readCalls, "no invented session to read after restart");
        assertFalse(lost.toString().contains("secret"));
    }

    /** Only adds a cursor leftover after a real ACCEPTED click; wraps the actual fake port. */
    static final class DelegatingAcceptedCursor implements com.gtnhrts.rts.api.interact.InteractionPort {
        final FakeInteraction delegate;
        DelegatingAcceptedCursor(FakeInteraction delegate) { this.delegate = delegate; }
        public com.gtnhrts.rts.api.interact.InteractionSession open(com.gtnhrts.rts.api.interact.InteractionTarget t,
                com.gtnhrts.rts.api.interact.OpenPolicy p) { return delegate.open(t, p); }
        public com.gtnhrts.rts.api.interact.WindowSnapshot read(com.gtnhrts.rts.api.interact.InteractionSession s) {
            return delegate.read(s);
        }
        public com.gtnhrts.rts.api.interact.ClickReceipt click(com.gtnhrts.rts.api.interact.InteractionSession s,
                com.gtnhrts.rts.api.interact.ClickOp op) {
            com.gtnhrts.rts.api.interact.ClickReceipt receipt = delegate.click(s, op);
            delegate.cursor = new CursorView("test:leftover", 1);
            return receipt;
        }
        public com.gtnhrts.rts.api.interact.CloseReceipt close(com.gtnhrts.rts.api.interact.InteractionSession s,
                CloseReason r) { return delegate.close(s, r); }
        public void abortPending(com.gtnhrts.rts.api.interact.InteractionSession s, String r) { delegate.abortPending(s, r); }
    }
}
