package com.gtnhrts.rts.test.autocore.window;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.window.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class WindowSessionProtocolTest {
    static final WorldPos POS = new WorldPos(0, new BlockPos(1, 64, 2));
    static final InteractionTarget TARGET = new InteractionTarget(POS, BlockFace.UP, "vanilla.chest", Set.of("interact"), 4096L);
    static final OpenPolicy POLICY = new OpenPolicy(10L, 5L, 3, false, true);
    static final String DIGEST = "layout-chest-27";
    static final CursorView EMPTY_CURSOR = new CursorView("", 0);

    static WindowProtocol p() { return new WindowProtocol(40L, WindowProtocolConfig.defaults()); }
    static WindowProtocol started() { WindowProtocol p = p(); assertEquals(WindowPhase.OPENING, p.beginOpen(TARGET, POLICY, DIGEST, 0L).phase()); return p; }
    static WindowSlot slot(int i, SlotRole role, String token, int count, int max) { return new WindowSlot(i, role, token, count, max); }
    static WindowSlot empty(int i, SlotRole role) { return slot(i, role, "", 0, 64); }
    static WindowSlot stone(int i, SlotRole role, int count) { return slot(i, role, "minecraft:stone", count, 64); }
    static WindowIdentity id(long seq, int windowId, int slotCount) {
        return new WindowIdentity(POS, "vanilla.chest", windowId, seq, slotCount, DIGEST);
    }
    static WindowIdentity id(long seq, int windowId, int slotCount, WorldPos target, String type, String digest) {
        return new WindowIdentity(target, type, windowId, seq, slotCount, digest);
    }
    static WindowSnapshot snap(WindowIdentity id, List<WindowSlot> slots, CursorView cursor, boolean fullySynced, long observedAt) {
        return new WindowSnapshot(id, slots, cursor, fullySynced, new Observation(observedAt, 0L, "test", Confidence.CONFIRMED));
    }
    static List<WindowSlot> standardSlots() {
        return List.of(stone(0, SlotRole.PLAYER, 16), empty(1, SlotRole.HOTBAR), empty(2, SlotRole.NORMAL));
    }
    static WindowSnapshot standard(WindowProtocol p, int windowId, long observedAt) {
        return snap(id(p.openSeq(), windowId, 3), standardSlots(), EMPTY_CURSOR, true, observedAt);
    }
    static WindowProtocol confirmed() {
        WindowProtocol p = started();
        WindowReadDecision d = p.onSnapshot(standard(p, 7, 0L), 0L);
        assertEquals(WindowPhase.CONFIRMED, d.phase()); assertTrue(d.clickable());
        return p;
    }
    static ClickOp click(String opId, WindowIdentity window, int slot, ClickKind kind, int button, String token, int count) {
        return new ClickOp(opId, window, slot, kind, button, token, count);
    }
    static ClickOp pickup(WindowProtocol p, String opId, int slot, int count) {
        WindowIdentity window = p.identity() != null ? p.identity() : id(p.openSeq(), 7, 3);
        return click(opId, window, slot, ClickKind.PICKUP, 0, "minecraft:stone", count);
    }
    static ClickLedgerEntry entry(WindowProtocol p, String opId) {
        return p.ledger().stream().filter(e -> e.opId().equals(opId)).findFirst().orElseThrow();
    }

    @Test void boundary1_staleIgnoredUnsyncedNotClickableThenFreshSyncedConfirms() {
        WindowProtocol p = p();
        assertEquals(WindowPhase.OPENING, p.beginOpen(TARGET, POLICY, DIGEST, 10L).phase());
        WindowSnapshot stale = snap(id(p.openSeq(), 7, 3), standardSlots(), EMPTY_CURSOR, true, 9L);
        WindowReadDecision d = p.onSnapshot(stale, 10L);
        assertEquals(WindowPhase.OPENING, d.phase()); assertFalse(d.fresh()); assertFalse(d.clickable()); assertEquals("RTS-INT-007", d.code());
        WindowSnapshot notSynced = snap(id(p.openSeq(), 7, 3), standardSlots(), EMPTY_CURSOR, false, 10L);
        d = p.onSnapshot(notSynced, 10L);
        assertEquals(WindowPhase.OPENING, d.phase()); assertFalse(d.clickable()); assertFalse(d.synced()); assertEquals("RTS-INT-007", d.code()); assertEquals(10L, p.openedAtTick());
        d = p.onSnapshot(standard(p, 7, 10L), 10L);
        assertEquals(WindowPhase.CONFIRMED, d.phase()); assertTrue(d.clickable()); assertTrue(d.fresh()); assertTrue(d.identityMatched()); assertTrue(d.synced()); assertNull(d.code());
        assertEquals(p.latestSnapshot().identity(), p.identity());
    }

    @Test void boundary2_predictedWindowNeverConfirmsAndOpenTimeoutRetriesUntilExhausted() {
        WindowProtocol p = p();
        p.beginOpen(TARGET, POLICY, DIGEST, 0L);
        WindowReadDecision predicted = p.onSnapshot(snap(id(p.openSeq(), 0, 3), standardSlots(), EMPTY_CURSOR, true, 0L), 0L);
        assertEquals(WindowPhase.OPENING, predicted.phase()); assertFalse(predicted.clickable()); assertEquals("RTS-INT-004", predicted.code());
        assertFalse(p.tick(10L).retryOpen());
        WindowTickDecision retry = p.tick(11L);
        assertTrue(retry.retryOpen()); assertEquals(42L, retry.openSeq()); assertEquals(42L, p.openSeq()); assertEquals(2, p.attempt().attemptNumber());
        assertTrue(p.tick(22L).retryOpen()); assertEquals(43L, p.openSeq());
        WindowTickDecision failed = p.tick(33L);
        assertEquals(WindowPhase.FAILED, failed.phase()); assertFalse(failed.retryOpen()); assertEquals("RTS-INT-004", failed.code()); assertEquals("rts.automation.windowproto.code.004", failed.messageKey());
    }

    @Test void boundary3_syncTimeoutRetriesAndExhaustionFailsWhileNeverClickable() {
        WindowProtocol p = p();
        p.beginOpen(TARGET, new OpenPolicy(100L, 5L, 2, false, true), DIGEST, 0L);
        WindowIdentity first = id(p.openSeq(), 7, 3);
        WindowSnapshot unsynced = snap(first, standardSlots(), EMPTY_CURSOR, false, 0L);
        WindowReadDecision d = p.onSnapshot(unsynced, 0L);
        assertEquals(WindowPhase.OPENING, d.phase()); assertFalse(d.clickable()); assertEquals(0L, p.openedAtTick());
        ClickDecision rejected = p.authorizeClick(click("opening", first, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16), 0L);
        assertFalse(rejected.allowed()); assertEquals("RTS-INT-004", rejected.code());
        assertFalse(p.tick(5L).retryOpen());
        WindowTickDecision retry = p.tick(6L);
        assertTrue(retry.retryOpen()); assertEquals(42L, retry.openSeq()); assertEquals(2, p.attempt().attemptNumber());
        d = p.onSnapshot(snap(id(p.openSeq(), 7, 3), standardSlots(), EMPTY_CURSOR, false, 6L), 6L);
        assertEquals(WindowPhase.OPENING, d.phase()); assertFalse(d.clickable()); assertEquals(6L, p.openedAtTick());
        WindowTickDecision failed = p.tick(12L);
        assertEquals(WindowPhase.FAILED, failed.phase()); assertEquals("RTS-INT-004", failed.code()); assertFalse(failed.retryOpen());
        assertEquals(ClickStatus.NOT_SENT, entry(p, "opening").status());
    }

    @Test void boundary4_identityMismatchByFieldFails005AndOpeningOldSeqIsIgnored() {
        WindowProtocol p = started();
        WindowReadDecision old = p.onSnapshot(snap(id(40L, 7, 3), standardSlots(), EMPTY_CURSOR, true, 0L), 0L);
        assertEquals(WindowPhase.OPENING, old.phase()); assertEquals("RTS-INT-007", old.code()); assertFalse(old.identityMatched());
        WorldPos otherPos = new WorldPos(1, new BlockPos(1, 64, 2));
        List<WindowIdentity> bad = List.of(
                id(p.openSeq(), 7, 3, otherPos, "vanilla.chest", DIGEST),
                id(p.openSeq(), 7, 3, POS, "vanilla.barrel", DIGEST),
                id(p.openSeq() + 1L, 7, 3, POS, "vanilla.chest", DIGEST),
                id(p.openSeq(), 7, 4, POS, "vanilla.chest", DIGEST),
                id(p.openSeq(), 7, 3, POS, "vanilla.chest", "other-layout"));
        for (WindowIdentity mismatch : bad) {
            WindowProtocol q = started();
            WindowReadDecision d = q.onSnapshot(snap(mismatch, standardSlots(), EMPTY_CURSOR, true, 0L), 0L);
            assertEquals(WindowPhase.FAILED, d.phase()); assertFalse(d.clickable()); assertEquals("RTS-INT-005", d.code());
            ClickDecision denied = q.authorizeClick(pickup(q, "after-bad", 0, 16), 0L);
            assertFalse(denied.allowed()); assertEquals("RTS-INT-005", denied.code());
        }
        WindowProtocol c = confirmed();
        WindowReadDecision oldAfterConfirm = c.onSnapshot(snap(id(40L, 7, 3), standardSlots(), EMPTY_CURSOR, true, 1L), 1L);
        assertEquals(WindowPhase.FAILED, oldAfterConfirm.phase()); assertEquals("RTS-INT-005", oldAfterConfirm.code()); assertFalse(oldAfterConfirm.clickable());
        WindowProtocol changedWindowId = confirmed();
        WindowReadDecision otherWindow = changedWindowId.onSnapshot(snap(id(changedWindowId.openSeq(), 8, 3), standardSlots(), EMPTY_CURSOR, true, 1L), 1L);
        assertEquals(WindowPhase.FAILED, otherWindow.phase()); assertEquals("RTS-INT-005", otherWindow.code());
    }

    @Test void boundary5_windowLostOrPredictedAfterConfirmFails006AndInFlightRemainsUnknown() {
        WindowProtocol p = confirmed();
        ClickOp op = pickup(p, "a", 0, 16);
        assertTrue(p.authorizeClick(op, 0L).allowed()); assertTrue(p.markSent("a", 1L));
        WindowReadDecision lost = p.onWindowLost(2L);
        assertEquals(WindowPhase.FAILED, lost.phase()); assertFalse(lost.clickable()); assertEquals("RTS-INT-006", lost.code());
        assertEquals(ClickStatus.UNKNOWN, entry(p, "a").status()); assertTrue(entry(p, "a").sent()); assertFalse(p.markSent("a", 2L));
        ClickDecision denied = p.authorizeClick(pickup(p, "b", 0, 16), 2L);
        assertFalse(denied.allowed()); assertEquals("RTS-INT-006", denied.code()); assertEquals(ClickStatus.NOT_SENT, entry(p, "b").status());
        assertEquals(CloseStatus.NOT_OWNED, p.close(CloseReason.ERROR, 2L).status());
        WindowProtocol q = confirmed();
        WindowReadDecision predictedAfter = q.onSnapshot(snap(id(q.openSeq(), 0, 3), standardSlots(), EMPTY_CURSOR, true, 1L), 1L);
        assertEquals(WindowPhase.FAILED, predictedAfter.phase()); assertEquals("RTS-INT-006", predictedAfter.code()); assertFalse(predictedAfter.clickable());
    }

    @Test void boundary6_clickPrechecksAreOrderedBurnedAndReplayReports018() {
        WindowProtocol opening = started();
        ClickDecision notConfirmed = opening.authorizeClick(pickup(opening, "u", 0, 16), 0L);
        assertFalse(notConfirmed.allowed()); assertEquals("RTS-INT-004", notConfirmed.code()); assertEquals(ClickStatus.NOT_SENT, entry(opening, "u").status());
        WindowProtocol p = confirmed();
        ClickDecision ok = p.authorizeClick(pickup(p, "a", 0, 16), 0L);
        assertTrue(ok.allowed()); assertFalse(ok.replay()); assertEquals("a", ok.opId());
        assertTrue(p.markSent("a", 1L));
        ClickDecision readRequired = p.authorizeClick(pickup(p, "b", 0, 16), 1L);
        assertFalse(readRequired.allowed()); assertEquals("RTS-INT-007", readRequired.code());
        WindowReadDecision read = p.onSnapshot(standard(p, 7, 1L), 1L);
        assertTrue(read.clickable());
        ClickDecision wrongWindow = p.authorizeClick(click("d", id(p.openSeq(), 99, 3), 0, ClickKind.PICKUP, 0, "minecraft:stone", 16), 1L);
        assertEquals("RTS-INT-005", wrongWindow.code());
        ClickDecision outOfRange = p.authorizeClick(click("e", p.identity(), 9, ClickKind.PICKUP, 0, "minecraft:stone", 16), 1L);
        assertEquals("RTS-INT-005", outOfRange.code());
        ClickDecision tokenChanged = p.authorizeClick(click("f", p.identity(), 0, ClickKind.PICKUP, 0, "minecraft:iron_ingot", 16), 1L);
        assertEquals("RTS-INT-007", tokenChanged.code());
        ClickDecision countChanged = p.authorizeClick(click("g", p.identity(), 0, ClickKind.PICKUP, 0, "minecraft:stone", 15), 1L);
        assertEquals("RTS-INT-007", countChanged.code());
        ClickDecision badButton = p.authorizeClick(click("h", p.identity(), 0, ClickKind.PICKUP_ALL, 1, "minecraft:stone", 16), 1L);
        assertEquals("RTS-INT-008", badButton.code());
        ClickDecision badPlace = p.authorizeClick(click("i", p.identity(), 0, ClickKind.PLACE, 0, "minecraft:stone", 16), 1L);
        assertEquals("RTS-INT-008", badPlace.code());
        for (String opId : List.of("b", "d", "e", "f", "g", "h", "i")) {
            assertFalse(p.markSent(opId, 1L)); assertEquals(ClickStatus.NOT_SENT, entry(p, opId).status()); assertFalse(entry(p, opId).sent());
        }
        ClickDecision replay = p.authorizeClick(click("b", p.identity(), 0, ClickKind.PICKUP, 0, "minecraft:stone", 16), 1L);
        assertFalse(replay.allowed()); assertTrue(replay.replay()); assertEquals("RTS-INT-018", replay.code()); assertEquals(1, p.ledger().stream().filter(e -> e.opId().equals("b")).count());
    }

    @Test void boundary7_firstResultWinsReadBarrierAndNonSuccessDoNotRecordAcceptedCounts() {
        WindowProtocol p = confirmed();
        assertTrue(p.authorizeClick(pickup(p, "a", 0, 16), 0L).allowed()); assertTrue(p.markSent("a", 1L));
        assertEquals(ClickStatus.UNKNOWN, entry(p, "a").status()); assertEquals(0, entry(p, "a").acceptedCount());
        assertTrue(p.recordResult("a", ClickStatus.ACCEPTED, 16, 2L));
        assertEquals(ClickStatus.ACCEPTED, entry(p, "a").status()); assertEquals(16, entry(p, "a").acceptedCount());
        ClickDecision unread = p.authorizeClick(pickup(p, "a2", 0, 16), 2L);
        assertFalse(unread.allowed()); assertEquals("RTS-INT-007", unread.code());
        assertTrue(p.onSnapshot(standard(p, 7, 2L), 2L).clickable());
        assertTrue(p.authorizeClick(pickup(p, "b", 0, 16), 2L).allowed()); assertTrue(p.markSent("b", 3L));
        assertTrue(p.recordResult("b", ClickStatus.PARTIAL, 8, 4L));
        assertEquals(ClickStatus.PARTIAL, entry(p, "b").status()); assertEquals(8, entry(p, "b").acceptedCount());
        assertTrue(p.onSnapshot(standard(p, 7, 4L), 4L).clickable());
        assertTrue(p.authorizeClick(pickup(p, "c", 0, 16), 4L).allowed()); assertTrue(p.markSent("c", 5L));
        assertTrue(p.recordResult("c", ClickStatus.TIMEOUT, 9, 6L)); assertEquals(0, entry(p, "c").acceptedCount());
        assertTrue(p.onSnapshot(standard(p, 7, 6L), 6L).clickable());
        assertTrue(p.authorizeClick(pickup(p, "d", 0, 16), 6L).allowed()); assertTrue(p.markSent("d", 7L));
        assertTrue(p.recordResult("d", ClickStatus.UNKNOWN, 9, 8L)); assertEquals(0, entry(p, "d").acceptedCount());
        assertTrue(p.onSnapshot(standard(p, 7, 8L), 8L).clickable());
        assertTrue(p.authorizeClick(pickup(p, "e", 0, 16), 8L).allowed());
    }

    @Test void boundary8_duplicateUnknownOrUnsentResultsAreIgnoredAndLedgerIsBounded() {
        WindowProtocol p = new WindowProtocol(40L, new WindowProtocolConfig(2, 8));
        p.beginOpen(TARGET, POLICY, DIGEST, 0L); p.onSnapshot(standard(p, 7, 0L), 0L);
        assertTrue(p.authorizeClick(pickup(p, "a", 0, 16), 0L).allowed());
        assertFalse(p.recordResult("a", ClickStatus.ACCEPTED, 16, 1L)); assertEquals(ClickStatus.NOT_SENT, entry(p, "a").status());
        assertFalse(p.recordResult("missing", ClickStatus.ACCEPTED, 1, 1L)); assertTrue(p.ledger().stream().noneMatch(e -> e.opId().equals("missing")));
        assertTrue(p.markSent("a", 1L)); assertTrue(p.recordResult("a", ClickStatus.ACCEPTED, 16, 2L));
        assertFalse(p.recordResult("a", ClickStatus.PARTIAL, 8, 3L)); assertEquals(ClickStatus.ACCEPTED, entry(p, "a").status()); assertEquals(16, entry(p, "a").acceptedCount());
        p.onSnapshot(standard(p, 7, 2L), 2L);
        assertTrue(p.authorizeClick(pickup(p, "b", 0, 16), 2L).allowed()); assertEquals(2, p.ledger().size());
        ClickDecision full = p.authorizeClick(pickup(p, "c", 0, 16), 2L);
        assertFalse(full.allowed()); assertFalse(full.replay()); assertEquals("RTS-INT-018", full.code()); assertEquals(2, p.ledger().size());
        assertTrue(p.ledger().stream().noneMatch(e -> e.opId().equals("c"))); assertFalse(p.markSent("c", 2L));
        ClickDecision replay = p.authorizeClick(pickup(p, "a", 0, 16), 2L);
        assertTrue(replay.replay()); assertEquals("RTS-INT-018", replay.code()); assertEquals(2, p.ledger().size());
    }

    @Test void boundary9_cursorRestorePlanThenReadbackAndCloseSequence() {
        WindowProtocol p = started();
        List<WindowSlot> slots = List.of(empty(0, SlotRole.NORMAL), stone(5, SlotRole.PLAYER, 0), empty(8, SlotRole.NORMAL));
        slots = List.of(empty(0, SlotRole.NORMAL), slot(5, SlotRole.PLAYER, "", 0, 64), empty(8, SlotRole.NORMAL));
        WindowSnapshot withCursor = snap(id(p.openSeq(), 7, 3), slots, new CursorView("minecraft:stone", 16), true, 0L);
        assertTrue(p.onSnapshot(withCursor, 0L).clickable());
        WindowCloseDecision pending = p.close(CloseReason.NORMAL, 1L);
        assertEquals(CloseStatus.CURSOR_PENDING, pending.status()); assertFalse(pending.closeAllowed()); assertTrue(pending.cursorPending()); assertNull(pending.code()); assertEquals(WindowPhase.CONFIRMED, p.phase());
        assertEquals(List.of(new CursorRestoreStep(5, SlotRole.PLAYER, 16, 64)), pending.restorePlan());
        List<WindowSlot> returned = List.of(empty(0, SlotRole.NORMAL), slot(5, SlotRole.PLAYER, "minecraft:stone", 16, 64), empty(8, SlotRole.NORMAL));
        WindowReadDecision read = p.onSnapshot(snap(id(p.openSeq(), 7, 3), returned, EMPTY_CURSOR, true, 2L), 2L);
        assertTrue(read.clickable()); assertTrue(read.synced());
        WindowCloseDecision allowed = p.close(CloseReason.NORMAL, 2L);
        assertTrue(allowed.closeAllowed()); assertEquals(WindowPhase.CLOSING, p.phase()); assertEquals(CloseStatus.CLOSED, allowed.status()); assertFalse(allowed.cursorPending());
        WindowCloseDecision closed = p.onClosed(3L, EMPTY_CURSOR);
        assertEquals(WindowPhase.CLOSED, p.phase()); assertEquals(CloseStatus.CLOSED, closed.status()); assertFalse(closed.closeAllowed()); assertFalse(closed.cursorPending()); assertNull(closed.code());
        assertEquals(CloseStatus.ALREADY_CLOSED, p.close(CloseReason.NORMAL, 4L).status()); assertEquals(CloseStatus.ALREADY_CLOSED, p.close(CloseReason.NORMAL, 4L).status());
    }

    @Test void boundary10_forbiddenFullOrTooManyStepsBlockCursorAndPlanOrderIsStable() {
        WindowProtocol blocked = started();
        List<WindowSlot> forbidden = List.of(empty(0, SlotRole.RESULT), empty(1, SlotRole.CRAFT_OUT), empty(2, SlotRole.ARMOR), empty(3, SlotRole.FLUID), empty(4, SlotRole.UNKNOWN), empty(5, SlotRole.OUTPUT));
        WindowSnapshot noPlace = snap(id(blocked.openSeq(), 7, 6), forbidden, new CursorView("minecraft:stone", 64), true, 0L);
        assertTrue(blocked.onSnapshot(noPlace, 0L).clickable());
        WindowCloseDecision b = blocked.close(CloseReason.NORMAL, 1L);
        assertEquals(CloseStatus.CURSOR_PENDING, b.status()); assertFalse(b.closeAllowed()); assertTrue(b.cursorPending()); assertEquals("RTS-INT-010", b.code()); assertTrue(b.restorePlan().isEmpty()); assertEquals(WindowPhase.CONFIRMED, blocked.phase());

        WindowProtocol limited = new WindowProtocol(40L, new WindowProtocolConfig(256, 2));
        limited.beginOpen(TARGET, POLICY, DIGEST, 0L);
        List<WindowSlot> fourEmpty = List.of(slot(0, SlotRole.PLAYER, "", 0, 16), slot(1, SlotRole.PLAYER, "", 0, 16), slot(2, SlotRole.PLAYER, "", 0, 16), slot(3, SlotRole.PLAYER, "", 0, 16));
        limited.onSnapshot(snap(id(limited.openSeq(), 7, 4), fourEmpty, new CursorView("minecraft:stone", 64), true, 0L), 0L);
        WindowCloseDecision tooMany = limited.close(CloseReason.NORMAL, 1L);
        assertEquals("RTS-INT-010", tooMany.code()); assertFalse(tooMany.closeAllowed()); assertTrue(tooMany.restorePlan().isEmpty());

        WindowProtocol ordered = started();
        CursorView cursor = new CursorView("minecraft:stone", 64);
        List<WindowSlot> mixed = List.of(
                slot(10, SlotRole.NORMAL, "minecraft:stone", 60, 64),
                slot(13, SlotRole.NORMAL, "", 0, 16),
                slot(2, SlotRole.HOTBAR, "minecraft:stone", 48, 64),
                slot(0, SlotRole.PLAYER, "minecraft:stone", 60, 64),
                slot(12, SlotRole.NORMAL, "", 0, 16),
                slot(5, SlotRole.PLAYER, "", 0, 16),
                slot(11, SlotRole.NORMAL, "minecraft:stone", 60, 64),
                slot(7, SlotRole.HOTBAR, "", 0, 16));
        ordered.onSnapshot(snap(id(ordered.openSeq(), 7, 8), mixed, cursor, true, 0L), 0L);
        WindowCloseDecision plan = ordered.close(CloseReason.NORMAL, 1L);
        assertEquals(CloseStatus.CURSOR_PENDING, plan.status()); assertFalse(plan.closeAllowed()); assertTrue(plan.cursorPending()); assertNull(plan.code());
        assertEquals(List.of(0, 2, 5, 7, 10, 11, 12), plan.restorePlan().stream().map(CursorRestoreStep::windowSlot).toList());
        assertEquals(List.of(4, 16, 16, 16, 4, 4, 4), plan.restorePlan().stream().map(CursorRestoreStep::amount).toList());
        assertEquals(64, plan.restorePlan().stream().mapToInt(CursorRestoreStep::amount).sum());
        assertTrue(plan.restorePlan().stream().allMatch(s -> s.role() == SlotRole.PLAYER || s.role() == SlotRole.HOTBAR || s.role() == SlotRole.NORMAL));
    }

    @Test void boundary11_yieldAbortsUnsentKeepsSentUnknownAndBlocksCursorWithoutClosing() {
        WindowProtocol p = started();
        List<WindowSlot> slots = List.of(stone(0, SlotRole.PLAYER, 16), empty(1, SlotRole.OUTPUT), empty(2, SlotRole.RESULT));
        WindowSnapshot s0 = snap(id(p.openSeq(), 7, 3), slots, new CursorView("minecraft:diamond", 16), true, 0L);
        assertTrue(p.onSnapshot(s0, 0L).clickable());
        assertTrue(p.authorizeClick(pickup(p, "a", 0, 16), 0L).allowed()); assertTrue(p.markSent("a", 1L));
        WindowSnapshot s1 = snap(id(p.openSeq(), 7, 3), slots, new CursorView("minecraft:diamond", 16), true, 1L);
        assertTrue(p.onSnapshot(s1, 1L).clickable());
        assertTrue(p.authorizeClick(pickup(p, "b", 0, 16), 1L).allowed());
        WindowYieldDecision y = p.yieldToPlayer("player_takeover", 2L);
        assertEquals(WindowPhase.YIELDED, y.phase()); assertEquals("player_takeover", y.trigger()); assertTrue(y.abortedPending()); assertTrue(y.cursorPending()); assertTrue(y.cursorBlocked()); assertEquals("RTS-INT-010", y.code());
        assertEquals(ClickStatus.UNKNOWN, entry(p, "a").status()); assertTrue(entry(p, "a").sent());
        assertEquals(ClickStatus.NOT_SENT, entry(p, "b").status()); assertFalse(entry(p, "b").sent()); assertFalse(p.markSent("b", 2L));
        ClickDecision afterYield = p.authorizeClick(pickup(p, "c", 0, 16), 2L);
        assertFalse(afterYield.allowed()); assertEquals("RTS-INT-011", afterYield.code()); assertEquals(ClickStatus.NOT_SENT, entry(p, "c").status());
        assertEquals(CloseStatus.NOT_OWNED, p.close(CloseReason.NORMAL, 2L).status());
        WindowProtocol q = started();
        List<WindowSlot> oneEmpty = List.of(empty(0, SlotRole.PLAYER));
        q.onSnapshot(snap(id(q.openSeq(), 7, 1), oneEmpty, new CursorView("minecraft:stone", 16), true, 0L), 0L);
        WindowYieldDecision clean = q.yieldToPlayer("esc", 1L);
        assertEquals(WindowPhase.YIELDED, clean.phase()); assertTrue(clean.cursorPending()); assertFalse(clean.cursorBlocked()); assertNull(clean.code());
    }

    @Test void boundary11_staleCloseReadAndOnClosedWithCursorNeverReportSuccess() {
        WindowProtocol stale = confirmed();
        assertTrue(stale.authorizeClick(pickup(stale, "a", 0, 16), 0L).allowed()); assertTrue(stale.markSent("a", 1L));
        WindowCloseDecision noRead = stale.close(CloseReason.NORMAL, 2L);
        assertEquals(CloseStatus.CURSOR_PENDING, noRead.status()); assertFalse(noRead.closeAllowed()); assertEquals("RTS-INT-007", noRead.code()); assertEquals(WindowPhase.CONFIRMED, stale.phase());
        for (String phase : List.of("OPENING", "IDLE", "FAILED", "YIELDED")) {
            WindowProtocol p = p();
            if (phase.equals("OPENING")) p.beginOpen(TARGET, POLICY, DIGEST, 0L);
            else if (phase.equals("FAILED")) { p.beginOpen(TARGET, POLICY, DIGEST, 0L); p.onWindowLost(1L); }
            else if (phase.equals("YIELDED")) { p.beginOpen(TARGET, POLICY, DIGEST, 0L); p.yieldToPlayer("pause", 1L); }
            assertEquals(CloseStatus.NOT_OWNED, p.close(CloseReason.NORMAL, 2L).status(), phase);
        }
        WindowProtocol p = confirmed();
        WindowCloseDecision close = p.close(CloseReason.NORMAL, 1L);
        assertTrue(close.closeAllowed()); assertEquals(CloseStatus.ALREADY_CLOSED, p.close(CloseReason.NORMAL, 1L).status());
        WindowCloseDecision badClosed = p.onClosed(2L, new CursorView("minecraft:diamond", 1));
        assertEquals(WindowPhase.CLOSED, p.phase()); assertEquals(CloseStatus.CLOSED, badClosed.status()); assertTrue(badClosed.cursorPending()); assertFalse(badClosed.closeAllowed()); assertEquals("RTS-INT-010", badClosed.code());
        assertEquals(CloseStatus.ALREADY_CLOSED, p.close(CloseReason.NORMAL, 3L).status());
    }

    @Test void invalidArgumentsFailFastAndBriefInvalidBeginIs016() {
        assertThrows(IllegalArgumentException.class, () -> new WindowProtocolConfig(0, 8));
        assertThrows(IllegalArgumentException.class, () -> p().beginOpen(null, POLICY, DIGEST, 0L));
        assertThrows(IllegalArgumentException.class, () -> p().beginOpen(TARGET, POLICY, null, 0L));
        assertThrows(IllegalArgumentException.class, () -> p().beginOpen(TARGET, POLICY, DIGEST, -1L));
        WindowProtocol p = p();
        WindowOpenDecision emptyDigest = p.beginOpen(TARGET, POLICY, "", 0L);
        assertEquals(WindowPhase.FAILED, emptyDigest.phase()); assertEquals("RTS-INT-016", emptyDigest.code()); assertEquals("rts.automation.windowproto.code.016", emptyDigest.messageKey());
        WindowProtocol q = started();
        assertThrows(IllegalStateException.class, () -> q.beginOpen(TARGET, POLICY, DIGEST, 1L));
        assertThrows(IllegalArgumentException.class, () -> q.yieldToPlayer("other", 1L));
        assertThrows(IllegalArgumentException.class, () -> q.tick(-1L));
        assertEquals(WindowProtocolConfig.defaults(), new WindowProtocolConfig(256, 8));
    }
}
