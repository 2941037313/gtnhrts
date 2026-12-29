package com.gtnhrts.rts.test.autocore.window;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.window.ClickReceiptObserver;
import com.gtnhrts.rts.autocore.window.ClickReceiptObserver.Readback;
import com.gtnhrts.rts.autocore.window.ClickReceiptObserver.Verdict;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Pure evidence rules for the W1a click receipt observer. No Minecraft class is touched: the
 * observer only compares the armed C0E, server S32/S30/S2F markers and a supplied readback.
 */
final class ClickReceiptObserverTest {
    private static final int CHEST = 63;
    private static final int TABLE = 46;
    private static final WorldPos POS = new WorldPos(0, new BlockPos(1, 2, 3));
    private static final long START = 10L;
    private static final long TIMEOUT = ClickReceiptObserver.DEFAULT_TIMEOUT_TICKS;

    private static final class Win {
        final int windowId;
        final int size;
        final WindowSlot[] slots;
        CursorView cursor = new CursorView("", 0);

        Win(int windowId, int size) {
            this.windowId = windowId;
            this.size = size;
            this.slots = new WindowSlot[size];
            for (int i = 0; i < size; i++) slots[i] = new WindowSlot(i, roleAt(size, i), "", 0, 64);
        }

        static SlotRole roleAt(int size, int index) {
            if (size == TABLE && index == 0) return SlotRole.OUTPUT;
            if (size == TABLE && index >= 1 && index <= 9) return SlotRole.CRAFT_IN;
            if (index >= size - 36 && index < size - 9) return SlotRole.PLAYER;
            if (index >= size - 9) return SlotRole.HOTBAR;
            return SlotRole.NORMAL;
        }

        Win set(int index, String token, int count) {
            slots[index] = new WindowSlot(index, roleAt(size, index), count == 0 ? "" : token, count, 64);
            return this;
        }

        Win cursor(String token, int count) {
            cursor = new CursorView(count == 0 ? "" : token, count);
            return this;
        }

        Readback read() {
            return new Readback(windowId, List.of(slots), cursor);
        }

        WindowIdentity identity() {
            return new WindowIdentity(POS, size == TABLE ? "vanilla.crafting_table" : "vanilla.chest", windowId, 1L, size, "digest");
        }
    }

    private static int mode(ClickKind kind) {
        return switch (kind) {
            case PICKUP, PLACE -> 0;
            case QUICK_MOVE -> 1;
            case SWAP_HOTBAR -> 2;
            case PICKUP_ALL -> 6;
            case DROP -> 4;
        };
    }

    private static ClickOp op(String id, Win win, int slot, ClickKind kind, int button, String token, int count) {
        return new ClickOp(id, win.identity(), slot, kind, button, token, count);
    }

    private static final class Sent {
        final ClickReceiptObserver observer = new ClickReceiptObserver(TIMEOUT);
        final Object connection = new Object();
        final Win before;
        final ClickOp op;
        final int action;

        Sent(Win before, int slot, ClickKind kind, int button, String token, int count, int action) {
            this.before = before;
            this.op = op("op-" + action, before, slot, kind, button, token, count);
            this.action = action;
            assertTrue(observer.arm(connection, op, before.read(), START), "arm");
            assertTrue(observer.sent(connection, before.windowId, slot, button, mode(kind), action), "sent");
        }

        Verdict acceptNow(Win after) {
            assertTrue(observer.confirmed(connection, before.windowId, action, true), "S32(true) must bind");
            return observer.evaluate(connection, op, after.read(), START + 1);
        }

        Verdict acceptNoReadback() {
            assertTrue(observer.confirmed(connection, before.windowId, action, true));
            return observer.evaluate(connection, op, null, START + 1);
        }
    }

    // ---- arm / lifecycle ----

    @Test
    void armRequiresBaselineToMatchOpAndRefusesConcurrentOrExpiredArms() {
        Win win = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        ClickReceiptObserver observer = new ClickReceiptObserver(TIMEOUT);
        Object conn = new Object();
        ClickOp pickup = op("a", win, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);
        assertFalse(observer.arm(null, pickup, win.read(), START));
        // A mismatched baseline never arms (bridge fails closed without sending a C0E).
        assertFalse(observer.arm(conn, pickup, new Win(7, CHEST).set(0, "minecraft:stone", 15).read(), START));
        assertFalse(observer.arm(conn, pickup, new Win(7, CHEST).set(0, "minecraft:dirt", 16).read(), START));
        assertFalse(observer.arm(conn, pickup, new Win(8, CHEST).set(0, "minecraft:stone", 16).read(), START));
        assertFalse(observer.arm(conn, pickup, new Win(7, CHEST - 1).set(0, "minecraft:stone", 16).read(), START));
        Win placeBase = new Win(7, CHEST);
        assertFalse(observer.arm(conn, op("place-no-cursor", placeBase, 0, ClickKind.PLACE, 0, "", 0), placeBase.read(), START));
        assertEquals(ClickReceiptObserver.State.IDLE, observer.state());
        assertFalse(observer.inFlight());

        assertTrue(observer.arm(conn, pickup, win.read(), START));
        assertTrue(observer.inFlight());
        assertEquals(ClickReceiptObserver.State.ARMED, observer.state());
        assertEquals("a", observer.armedOpId());
        assertTrue(observer.sent(conn, 7, 0, 0, 0, 3));
        assertFalse(observer.arm(conn, op("b", win, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16), win.read(), START + 1),
                "a second click must not arm while one is in flight");
        // At the timeout boundary the old in-flight action can no longer be pending; a fresh arm
        // replaces it and old action numbers never bind to the new op.
        ClickOp fresh = op("fresh", win, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);
        assertFalse(observer.arm(conn, fresh, win.read(), START + TIMEOUT - 1));
        assertTrue(observer.arm(conn, fresh, win.read(), START + TIMEOUT));
        assertTrue(observer.sent(conn, 7, 0, 0, 0, 9));
        assertFalse(observer.sent(conn, 7, 0, 0, 0, 10), "only the first C0E binds the armed op");
        assertFalse(observer.confirmed(conn, 7, 3, true));
        assertTrue(observer.confirmed(conn, 7, 9, true));
    }

    @Test
    void inFlightOpCanBeReplacedAtItsOwnTimeoutByArm() {
        Win win = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        ClickReceiptObserver observer = new ClickReceiptObserver(TIMEOUT);
        Object conn = new Object();
        ClickOp first = op("first", win, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);
        assertTrue(observer.arm(conn, first, win.read(), START));
        assertTrue(observer.sent(conn, 7, 0, 0, 0, 1));
        assertFalse(observer.arm(conn, op("second", win, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16), win.read(), START + TIMEOUT - 1));
        assertTrue(observer.arm(conn, op("second", win, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16), win.read(), START + TIMEOUT),
                "at the timeout boundary the old click can no longer be pending for the executor");
    }

    // ---- accepted / partial ----

    @Test
    void acceptedRequiresMatchingS32AndConsistentReadback() {
        Win before = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Win after = new Win(7, CHEST);
        after.cursor("minecraft:stone", 16);
        Sent sent = new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 42);

        // Client prediction/readback alone must never confirm; no S32 yet.
        assertNull(sent.observer.evaluate(sent.connection, sent.op, after.read(), START + 1));
        // Foreign acknowledgements are ignored: wrong action, wrong window, wrong connection.
        assertFalse(sent.observer.confirmed(sent.connection, 7, 41, true));
        assertFalse(sent.observer.confirmed(sent.connection, 8, 42, true));
        assertFalse(sent.observer.confirmed(new Object(), 7, 42, true));
        assertNull(sent.observer.evaluate(sent.connection, sent.op, after.read(), START + 1));
        assertTrue(sent.observer.confirmed(sent.connection, 7, 42, true), "correct S32(true) binds");

        // S32(true) without a readback is not enough.
        assertTrue(sent.observer.awaitingReadback());
        assertNull(sent.observer.evaluate(sent.connection, sent.op, null, START + 1));
        // Readback for another window / mismatched effects is inconsistent, never ACCEPTED.
        assertNull(sent.observer.evaluate(sent.connection, sent.op, new Win(8, CHEST).cursor("minecraft:stone", 16).read(), START + 1));
        Win unchanged = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Win wrongToken = new Win(7, CHEST).cursor("minecraft:dirt", 16);
        Win wrongCount = new Win(7, CHEST).set(0, "minecraft:stone", 3).cursor("minecraft:stone", 12);
        Sent second = new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 43);
        assertTrue(second.observer.confirmed(second.connection, 7, 43, true));
        assertNull(second.observer.evaluate(second.connection, second.op, unchanged.read(), START + 1));
        assertNull(second.observer.evaluate(second.connection, second.op, wrongToken.read(), START + 1));
        assertNull(second.observer.evaluate(second.connection, second.op, wrongCount.read(), START + 1));

        Sent good = new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 44);
        Verdict verdict = good.acceptNow(after);
        assertNotNull(verdict);
        assertEquals(ClickStatus.ACCEPTED, verdict.status());
        assertEquals(16, verdict.acceptedCount());
        assertEquals("accepted-readback", verdict.detail());
        assertEquals(ClickReceiptObserver.State.VERDICT, good.observer.state());
        assertFalse(good.observer.inFlight());
        // Repeated evaluate for the same op returns the cached verdict; a different op never matches.
        assertEquals(verdict, good.observer.evaluate(good.connection, good.op, after.read(), START + 2));
        assertNull(good.observer.evaluate(good.connection, op("other", before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16), after.read(), START + 2));
        assertNull(good.observer.evaluate(new Object(), good.op, after.read(), START + 2));
    }

    @Test
    void predictionWithoutServerAckTimesOutAndLateAckCannotConfirm() {
        Win before = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Win predicted = new Win(7, CHEST).cursor("minecraft:stone", 16);
        Sent sent = new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 7);
        for (long tick = START + 1; tick < START + TIMEOUT; tick++) {
            assertNull(sent.observer.evaluate(sent.connection, sent.op, predicted.read(), tick));
            assertEquals(ClickReceiptObserver.State.SENT, sent.observer.state());
        }
        assertNull(sent.observer.evaluate(sent.connection, sent.op, predicted.read(), START + TIMEOUT));
        assertEquals(ClickReceiptObserver.State.INVALID, sent.observer.state());
        assertFalse(sent.observer.inFlight());
        // A late S32(true) after expiry is ignored and the prediction is still not a receipt.
        assertFalse(sent.observer.confirmed(sent.connection, 7, 7, true));
        assertNull(sent.observer.evaluate(sent.connection, sent.op, predicted.read(), START + TIMEOUT + 1));
        assertNull(sent.observer.evaluate(sent.connection, sent.op, predicted.read(), 0L));
    }

    @Test
    void partialReadbackIsReportedAsPartialAndNeverAccepted() {
        // PICKUP half: 16 -> cursor 8, slot 8.
        Win beforeHalf = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Win afterHalf = new Win(7, CHEST).set(0, "minecraft:stone", 8).cursor("minecraft:stone", 8);
        Verdict half = new Sent(beforeHalf, 0, ClickKind.PICKUP, 1, "minecraft:stone", 16, 1).acceptNow(afterHalf);
        assertNotNull(half);
        assertEquals(ClickStatus.ACCEPTED, half.status());
        assertEquals(8, half.acceptedCount());

        // PICKUP whole stack but only 5 arrived: consistent partial effect -> PARTIAL(5).
        Win before = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Win partial = new Win(7, CHEST).set(0, "minecraft:stone", 11).cursor("minecraft:stone", 5);
        Verdict partialPickup = new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 2).acceptNow(partial);
        assertNotNull(partialPickup);
        assertEquals(ClickStatus.PARTIAL, partialPickup.status());
        assertEquals(5, partialPickup.acceptedCount());
        assertEquals("partial-readback", partialPickup.detail());

        // PLACE 10 into an empty slot but only 4 placed: PARTIAL(4).
        Win placeBefore = new Win(7, CHEST).cursor("minecraft:stone", 10);
        Win placeAfter = new Win(7, CHEST).set(30, "minecraft:stone", 4).cursor("minecraft:stone", 6);
        Verdict partialPlace = new Sent(placeBefore, 30, ClickKind.PLACE, 0, "", 0, 3).acceptNow(placeAfter);
        assertNotNull(partialPlace);
        assertEquals(ClickStatus.PARTIAL, partialPlace.status());
        assertEquals(4, partialPlace.acceptedCount());

        // Shift-click that moved 14 of 64 because the destination filled: PARTIAL(14), items conserved.
        Win moveBefore = new Win(7, CHEST).set(30, "minecraft:stone", 64);
        Win moveAfter = new Win(7, CHEST).set(30, "minecraft:stone", 50).set(54, "minecraft:stone", 14);
        Verdict partialMove = new Sent(moveBefore, 30, ClickKind.QUICK_MOVE, 0, "minecraft:stone", 64, 4).acceptNow(moveAfter);
        assertNotNull(partialMove);
        assertEquals(ClickStatus.PARTIAL, partialMove.status());
        assertEquals(14, partialMove.acceptedCount());
    }

    // ---- rejected ----

    @Test
    void rejectedRequiresS32FalseThenWholeWindowResyncThenCursorResync() {
        Win win = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Object conn = new Object();

        // S32(false) alone is not a rejection.
        ClickReceiptObserver alone = new ClickReceiptObserver(TIMEOUT);
        ClickOp op = op("rej", win, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);
        assertTrue(alone.arm(conn, op, win.read(), START));
        assertTrue(alone.sent(conn, 7, 0, 0, 0, 5));
        assertFalse(alone.confirmed(conn, 7, 6, false), "wrong action number is ignored");
        assertFalse(alone.confirmed(conn, 8, 5, false), "wrong window is ignored");
        assertFalse(alone.confirmed(new Object(), 7, 5, false), "wrong connection is ignored");
        assertTrue(alone.confirmed(conn, 7, 5, false));
        assertNull(alone.evaluate(conn, op, win.read(), START + 1));
        assertEquals(ClickReceiptObserver.State.REJECTED, alone.state());

        // + S30(whole window) but no cursor S2F is still not a rejection.
        assertTrue(alone.windowItems(conn, 7, CHEST));
        assertNull(alone.evaluate(conn, op, win.read(), START + 2));

        // + S2F(-1, -1) completes the marker sequence; no readback is needed.
        assertTrue(alone.setSlot(conn, -1, -1, 16));
        Verdict rejected = alone.evaluate(conn, op, null, START + 3);
        assertNotNull(rejected);
        assertEquals(ClickStatus.REJECTED, rejected.status());
        assertEquals(0, rejected.acceptedCount());
        assertEquals("rejected-resync", rejected.detail());
        assertFalse(alone.inFlight());
        assertEquals(rejected, alone.evaluate(conn, op, null, START + 4), "verdict is cached once complete");
    }

    @Test
    void incompleteOrOutOfOrderRejectionResyncNeverYieldsRejected() {
        Win win = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Object conn = new Object();
        ClickOp op = op("rej2", win, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);

        // Cursor S2F before S30 does not count; the required order is S30 then cursor S2F.
        ClickReceiptObserver early = new ClickReceiptObserver(TIMEOUT);
        assertTrue(early.arm(conn, op, win.read(), START));
        assertTrue(early.sent(conn, 7, 0, 0, 0, 1));
        assertTrue(early.confirmed(conn, 7, 1, false));
        assertTrue(early.setSlot(conn, -1, -1, 16));
        assertNull(early.evaluate(conn, op, null, START + 1));
        assertTrue(early.windowItems(conn, 7, CHEST));
        assertNull(early.evaluate(conn, op, null, START + 2), "cursor resync arrived before the window resync");

        // S2F for another slot is not a cursor resync.
        ClickReceiptObserver otherSlot = new ClickReceiptObserver(TIMEOUT);
        assertTrue(otherSlot.arm(conn, op, win.read(), START));
        assertTrue(otherSlot.sent(conn, 7, 0, 0, 0, 1));
        assertTrue(otherSlot.confirmed(conn, 7, 1, false));
        assertTrue(otherSlot.windowItems(conn, 7, CHEST));
        assertTrue(otherSlot.setSlot(conn, 7, 0, 0));
        assertNull(otherSlot.evaluate(conn, op, null, START + 1));

        // S30 for a different window invalidates the action.
        ClickReceiptObserver wrongWindow = new ClickReceiptObserver(TIMEOUT);
        assertTrue(wrongWindow.arm(conn, op, win.read(), START));
        assertTrue(wrongWindow.sent(conn, 7, 0, 0, 0, 1));
        assertTrue(wrongWindow.confirmed(conn, 7, 1, false));
        assertFalse(wrongWindow.windowItems(conn, 8, CHEST));
        assertEquals(ClickReceiptObserver.State.INVALID, wrongWindow.state());
        assertFalse(wrongWindow.setSlot(conn, -1, -1, 0));
        assertNull(wrongWindow.evaluate(conn, op, null, START + 1));

        // S30 with the wrong slot count means the window was replaced, not resynced.
        ClickReceiptObserver wrongSize = new ClickReceiptObserver(TIMEOUT);
        assertTrue(wrongSize.arm(conn, op, win.read(), START));
        assertTrue(wrongSize.sent(conn, 7, 0, 0, 0, 1));
        assertTrue(wrongSize.confirmed(conn, 7, 1, false));
        assertFalse(wrongSize.windowItems(conn, 7, CHEST - 1));
        assertEquals(ClickReceiptObserver.State.INVALID, wrongSize.state());

        // A conflicting S32(true) after S32(false) invalidates instead of accepting.
        ClickReceiptObserver conflict = new ClickReceiptObserver(TIMEOUT);
        assertTrue(conflict.arm(conn, op, win.read(), START));
        assertTrue(conflict.sent(conn, 7, 0, 0, 0, 1));
        assertTrue(conflict.confirmed(conn, 7, 1, false));
        assertFalse(conflict.confirmed(conn, 7, 1, true));
        assertEquals(ClickReceiptObserver.State.INVALID, conflict.state());
        assertNull(conflict.evaluate(conn, op, null, START + 1));
    }

    // ---- invalidation ----

    @Test
    void connectionSwitchInvalidatesAndNeverAcceptsOldTraffic() {
        Win before = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Win after = new Win(7, CHEST).cursor("minecraft:stone", 16);
        Object conn = new Object();
        Object other = new Object();
        ClickReceiptObserver observer = new ClickReceiptObserver(TIMEOUT);
        ClickOp op = op("conn", before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);
        assertTrue(observer.arm(conn, op, before.read(), START));
        assertTrue(observer.sent(conn, 7, 0, 0, 0, 1));
        assertNull(observer.evaluate(other, op, after.read(), START + 1));
        assertEquals(ClickReceiptObserver.State.INVALID, observer.state());
        assertFalse(observer.confirmed(other, 7, 1, true));
        assertFalse(observer.confirmed(conn, 7, 1, true));
        assertNull(observer.evaluate(conn, op, after.read(), START + 2));
        assertNull(observer.evaluate(other, op, after.read(), START + 2));
        // A fresh op on the new connection can still be observed.
        ClickOp next = op("conn-next", before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);
        assertTrue(observer.arm(other, next, before.read(), START + 3));
        assertTrue(observer.sent(other, 7, 0, 0, 0, 2));
        assertNotNull(new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 3).acceptNow(after));
    }

    @Test
    void windowSwitchInvalidatesPendingAcceptedAndRejectedActions() {
        Win before = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Object conn = new Object();
        ClickOp op = op("win", before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);

        // S30 for another window while sent: window switched -> invalid, late S32(false/true) ignored.
        ClickReceiptObserver switched = new ClickReceiptObserver(TIMEOUT);
        assertTrue(switched.arm(conn, op, before.read(), START));
        assertTrue(switched.sent(conn, 7, 0, 0, 0, 1));
        assertFalse(switched.windowItems(conn, 8, CHEST));
        assertEquals(ClickReceiptObserver.State.INVALID, switched.state());
        assertFalse(switched.confirmed(conn, 7, 1, true));
        assertNull(switched.evaluate(conn, op, before.read(), START + 1));

        // S2F for the player inventory (window 0) while sent: window switch -> invalid.
        ClickReceiptObserver inventorySync = new ClickReceiptObserver(TIMEOUT);
        assertTrue(inventorySync.arm(conn, op, before.read(), START));
        assertTrue(inventorySync.sent(conn, 7, 0, 0, 0, 1));
        assertFalse(inventorySync.setSlot(conn, 0, 3, 5));
        assertEquals(ClickReceiptObserver.State.INVALID, inventorySync.state());

        // Accepted ack followed by a readback from a different window: invalid, never accepted.
        ClickReceiptObserver readbackSwitch = new ClickReceiptObserver(TIMEOUT);
        assertTrue(readbackSwitch.arm(conn, op, before.read(), START));
        assertTrue(readbackSwitch.sent(conn, 7, 0, 0, 0, 1));
        assertTrue(readbackSwitch.confirmed(conn, 7, 1, true));
        assertNull(readbackSwitch.evaluate(conn, op, new Win(8, CHEST).cursor("minecraft:stone", 16).read(), START + 1));
        assertEquals(ClickReceiptObserver.State.INVALID, readbackSwitch.state());
        assertNull(readbackSwitch.evaluate(conn, op, new Win(7, CHEST).cursor("minecraft:stone", 16).read(), START + 2));

        // An S2F for another window during rejection invalidates instead of completing the resync.
        ClickReceiptObserver rejectSwitch = new ClickReceiptObserver(TIMEOUT);
        assertTrue(rejectSwitch.arm(conn, op, before.read(), START));
        assertTrue(rejectSwitch.sent(conn, 7, 0, 0, 0, 1));
        assertTrue(rejectSwitch.confirmed(conn, 7, 1, false));
        assertTrue(rejectSwitch.windowItems(conn, 7, CHEST));
        assertFalse(rejectSwitch.setSlot(conn, 9, 0, 0));
        assertEquals(ClickReceiptObserver.State.INVALID, rejectSwitch.state());
        assertNull(rejectSwitch.evaluate(conn, op, null, START + 1));
    }

    // ---- click-kind expected effects ----

    @Test
    void pickupCoversWholeHalfMergeAndDifferentItemSwap() {
        // Whole stack with empty cursor: 16 stone moves to the cursor.
        Win before = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Verdict whole = new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 1)
                .acceptNow(new Win(7, CHEST).cursor("minecraft:stone", 16));
        assertNotNull(whole);
        assertEquals(ClickStatus.ACCEPTED, whole.status());
        assertEquals(16, whole.acceptedCount());

        // Half stack (button 1) rounds up: 16 -> 8.
        Verdict half = new Sent(before, 0, ClickKind.PICKUP, 1, "minecraft:stone", 16, 2)
                .acceptNow(new Win(7, CHEST).set(0, "minecraft:stone", 8).cursor("minecraft:stone", 8));
        assertEquals(ClickStatus.ACCEPTED, half.status());
        assertEquals(8, half.acceptedCount());

        // Same-item cursor merges into the slot (mode 0, button 0).
        Win mergeBefore = new Win(7, CHEST).set(0, "minecraft:stone", 16).cursor("minecraft:stone", 16);
        Verdict merge = new Sent(mergeBefore, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 3)
                .acceptNow(new Win(7, CHEST).set(0, "minecraft:stone", 32));
        assertEquals(ClickStatus.ACCEPTED, merge.status());
        assertEquals(16, merge.acceptedCount());

        // Different-item cursor swaps with the slot.
        Win swapBefore = new Win(7, CHEST).set(0, "minecraft:stone", 16).cursor("minecraft:dirt", 5);
        Verdict swap = new Sent(swapBefore, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 4)
                .acceptNow(new Win(7, CHEST).set(0, "minecraft:dirt", 5).cursor("minecraft:stone", 16));
        assertEquals(ClickStatus.ACCEPTED, swap.status());
        assertEquals(16, swap.acceptedCount());

        // A slot left with the wrong count is inconsistent.
        assertNull(new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 5)
                .acceptNow(new Win(7, CHEST).set(0, "minecraft:stone", 1).cursor("minecraft:stone", 16)));
    }

    @Test
    void placeCoversEmptyStackMergeSingleAndDeniedOutputSlot() {
        // Place all onto an empty slot.
        Win before = new Win(7, CHEST).cursor("minecraft:stone", 10);
        Verdict placed = new Sent(before, 30, ClickKind.PLACE, 0, "", 0, 1)
                .acceptNow(new Win(7, CHEST).set(30, "minecraft:stone", 10));
        assertEquals(ClickStatus.ACCEPTED, placed.status());
        assertEquals(10, placed.acceptedCount());

        // Place onto a same-item stack respects max stack (4 of 10 fit).
        Win mergeBefore = new Win(7, CHEST).set(30, "minecraft:stone", 60).cursor("minecraft:stone", 10);
        Verdict merged = new Sent(mergeBefore, 30, ClickKind.PLACE, 0, "minecraft:stone", 60, 2)
                .acceptNow(new Win(7, CHEST).set(30, "minecraft:stone", 64).cursor("minecraft:stone", 6));
        assertEquals(ClickStatus.ACCEPTED, merged.status());
        assertEquals(4, merged.acceptedCount());

        // Place one (button 1).
        Win oneBefore = new Win(7, CHEST).cursor("minecraft:stone", 10);
        Verdict one = new Sent(oneBefore, 30, ClickKind.PLACE, 1, "", 0, 3)
                .acceptNow(new Win(7, CHEST).set(30, "minecraft:stone", 1).cursor("minecraft:stone", 9));
        assertEquals(ClickStatus.ACCEPTED, one.status());
        assertEquals(1, one.acceptedCount());

        // Different-item placement is not a valid protocol gesture; never accepted.
        Win occupied = new Win(7, CHEST).set(30, "minecraft:stone", 16).cursor("minecraft:dirt", 5);
        assertNull(new Sent(occupied, 30, ClickKind.PLACE, 0, "minecraft:stone", 16, 4)
                .acceptNow(new Win(7, CHEST).set(30, "minecraft:dirt", 5).cursor("minecraft:stone", 16)));

        // Placing into the crafting result slot is denied by the protocol/observer.
        Win table = new Win(5, TABLE).cursor("minecraft:stone", 10);
        assertNull(new Sent(table, 0, ClickKind.PLACE, 0, "", 0, 5)
                .acceptNow(new Win(5, TABLE).set(0, "minecraft:stone", 10)));
    }

    @Test
    void craftingResultPickupAndQuickMoveAllowRefillOrEmpyResultAndNeverCountGridLoss() {
        // Pickup one furnace from result: grid consumed, result empty.
        Win table = new Win(5, TABLE).set(0, "minecraft:furnace", 1).set(1, "minecraft:cobblestone", 1);
        Verdict pickup = new Sent(table, 0, ClickKind.PICKUP, 0, "minecraft:furnace", 1, 1)
                .acceptNow(new Win(5, TABLE).cursor("minecraft:furnace", 1));
        assertEquals(ClickStatus.ACCEPTED, pickup.status());
        assertEquals(1, pickup.acceptedCount());

        // Pickup from a refilled result slot (4 planks remain for another craft): cursor gets 4, slot stays 4.
        Win refill = new Win(5, TABLE).set(0, "minecraft:planks", 4).set(1, "minecraft:log", 2);
        Verdict refilled = new Sent(refill, 0, ClickKind.PICKUP, 0, "minecraft:planks", 4, 2)
                .acceptNow(new Win(5, TABLE).set(0, "minecraft:planks", 4).cursor("minecraft:planks", 4));
        assertEquals(ClickStatus.ACCEPTED, refilled.status());
        assertEquals(4, refilled.acceptedCount());

        // Partial pickup from a refilled result: only 2 reached the cursor.
        Verdict partialRefill = new Sent(refill, 0, ClickKind.PICKUP, 0, "minecraft:planks", 4, 3)
                .acceptNow(new Win(5, TABLE).set(0, "minecraft:planks", 4).cursor("minecraft:planks", 2));
        assertNotNull(partialRefill);
        assertEquals(ClickStatus.PARTIAL, partialRefill.status());
        assertEquals(2, partialRefill.acceptedCount());

        // Quick-move result: 1 furnace to player slot 10, grid consumed, result empty.
        Win moveTable = new Win(5, TABLE).set(0, "minecraft:furnace", 1)
                .set(2, "minecraft:cobblestone", 1).set(9, "minecraft:cobblestone", 1);
        Win moved = new Win(5, TABLE).set(10, "minecraft:furnace", 1);
        Verdict quick = new Sent(moveTable, 0, ClickKind.QUICK_MOVE, 0, "minecraft:furnace", 1, 4).acceptNow(moved);
        assertEquals(ClickStatus.ACCEPTED, quick.status());
        assertEquals(1, quick.acceptedCount());

        // Quick-move a refilled result: player gained 4 planks, result refilled, grid lost one log.
        Win quickRefillBefore = new Win(5, TABLE).set(0, "minecraft:planks", 4).set(1, "minecraft:log", 2);
        Win quickRefillAfter = new Win(5, TABLE).set(0, "minecraft:planks", 4).set(1, "minecraft:log", 1)
                .set(10, "minecraft:planks", 4);
        Verdict quickRefill = new Sent(quickRefillBefore, 0, ClickKind.QUICK_MOVE, 0, "minecraft:planks", 4, 5)
                .acceptNow(quickRefillAfter);
        assertEquals(ClickStatus.ACCEPTED, quickRefill.status());
        assertEquals(4, quickRefill.acceptedCount());

        // Quick-move of a full result stack into a nearly-full inventory: 5 of 8 moved, 3 remain in
        // the result slot -> consistent partial movement, never a full ACCEPTED.
        Win partialMoveBefore = new Win(5, TABLE).set(0, "minecraft:planks", 8);
        Win partialMoveAfter = new Win(5, TABLE).set(0, "minecraft:planks", 3).set(10, "minecraft:planks", 5);
        Verdict partialMove = new Sent(partialMoveBefore, 0, ClickKind.QUICK_MOVE, 0, "minecraft:planks", 8, 7)
                .acceptNow(partialMoveAfter);
        assertNotNull(partialMove);
        assertEquals(ClickStatus.PARTIAL, partialMove.status());
        assertEquals(5, partialMove.acceptedCount());

        // Quick-move with no room in the player inventory moves nothing: not accepted.
        assertNull(new Sent(quickRefillBefore, 0, ClickKind.QUICK_MOVE, 0, "minecraft:planks", 4, 6)
                .acceptNow(new Win(5, TABLE).set(0, "minecraft:planks", 4).set(1, "minecraft:log", 2)));
    }

    @Test
    void quickMoveConservesItemsAndSwapCoversPlayerSideAndContainerSide() {
        // Player main slot -> hotbar: 64 stone conserved, 64 moved.
        Win moveBefore = new Win(7, CHEST).set(30, "minecraft:stone", 64);
        Win moveAfter = new Win(7, CHEST).set(54, "minecraft:stone", 64);
        Verdict quick = new Sent(moveBefore, 30, ClickKind.QUICK_MOVE, 0, "minecraft:stone", 64, 1).acceptNow(moveAfter);
        assertEquals(ClickStatus.ACCEPTED, quick.status());
        assertEquals(64, quick.acceptedCount());

        // Loss violates conservation -> inconsistent.
        Win lost = new Win(7, CHEST).set(54, "minecraft:stone", 60);
        Sent conservation = new Sent(moveBefore, 30, ClickKind.QUICK_MOVE, 0, "minecraft:stone", 64, 2);
        assertTrue(conservation.observer.confirmed(conservation.connection, 7, 2, true));
        assertNull(conservation.observer.evaluate(conservation.connection, conservation.op, lost.read(), START + 1));

        // Player-side hotbar swap: main slot stone 16 <-> hotbar slot 54 dirt 5.
        Win swapBefore = new Win(7, CHEST).set(30, "minecraft:stone", 16).set(54, "minecraft:dirt", 5);
        Win swapAfter = new Win(7, CHEST).set(30, "minecraft:dirt", 5).set(54, "minecraft:stone", 16);
        Verdict swap = new Sent(swapBefore, 30, ClickKind.SWAP_HOTBAR, 0, "minecraft:stone", 16, 3).acceptNow(swapAfter);
        assertEquals(ClickStatus.ACCEPTED, swap.status());
        assertEquals(16, swap.acceptedCount());

        // Container-side swap into an empty hotbar slot.
        Win containerBefore = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Win containerAfter = new Win(7, CHEST).set(54, "minecraft:stone", 16);
        Verdict container = new Sent(containerBefore, 0, ClickKind.SWAP_HOTBAR, 0, "minecraft:stone", 16, 4).acceptNow(containerAfter);
        assertEquals(ClickStatus.ACCEPTED, container.status());
        assertEquals(16, container.acceptedCount());

        // Container-side swap with a non-empty hotbar: hotbar stack goes to the first empty inventory
        // slot (inventory order: hotbar first, then main), hotbar receives the clicked stack.
        Win busyBefore = new Win(7, CHEST).set(0, "minecraft:stone", 16).set(54, "minecraft:dirt", 5);
        Win busyAfter = new Win(7, CHEST).set(54, "minecraft:stone", 16).set(55, "minecraft:dirt", 5);
        Verdict busy = new Sent(busyBefore, 0, ClickKind.SWAP_HOTBAR, 0, "minecraft:stone", 16, 5).acceptNow(busyAfter);
        assertEquals(ClickStatus.ACCEPTED, busy.status());
        assertEquals(16, busy.acceptedCount());

        // Swapping a slot with its own hotbar slot is a no-op and never accepted.
        assertNull(new Sent(swapBefore, 54, ClickKind.SWAP_HOTBAR, 0, "minecraft:dirt", 5, 6)
                .acceptNow(swapBefore));
    }

    @Test
    void pickupAllAndDropAreFailClosed() {
        // PICKUP_ALL is not readback-verified; even a matching-looking state must never be accepted.
        Win before = new Win(7, CHEST).set(0, "minecraft:stone", 16).cursor("minecraft:stone", 10);
        Win after = new Win(7, CHEST).cursor("minecraft:stone", 26);
        Sent pickupAll = new Sent(before, 0, ClickKind.PICKUP_ALL, 0, "minecraft:stone", 16, 1);
        assertTrue(pickupAll.observer.confirmed(pickupAll.connection, 7, 1, true));
        assertNull(pickupAll.observer.evaluate(pickupAll.connection, pickupAll.op, after.read(), START + 1));
        assertNull(pickupAll.observer.evaluate(pickupAll.connection, pickupAll.op, before.read(), START + 1));

        Sent drop = new Sent(before, 0, ClickKind.DROP, 0, "minecraft:stone", 16, 2);
        assertTrue(drop.observer.confirmed(drop.connection, 7, 2, true));
        assertNull(drop.observer.evaluate(drop.connection, drop.op, before.read(), START + 1));
    }

    @Test
    void duplicateAcksAndReplayNeverDoubleCountOrAcceptConflicts() {
        Win before = new Win(7, CHEST).set(0, "minecraft:stone", 16);
        Win after = new Win(7, CHEST).cursor("minecraft:stone", 16);
        Sent sent = new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 5);
        assertTrue(sent.observer.confirmed(sent.connection, 7, 5, true));
        assertTrue(sent.observer.confirmed(sent.connection, 7, 5, true), "duplicate S32(true) is idempotent");
        Verdict verdict = sent.observer.evaluate(sent.connection, sent.op, after.read(), START + 1);
        assertEquals(ClickStatus.ACCEPTED, verdict.status());
        assertEquals(16, verdict.acceptedCount());
        assertEquals(verdict, sent.observer.evaluate(sent.connection, sent.op, after.read(), START + 2));
        assertFalse(sent.observer.confirmed(sent.connection, 7, 5, true), "duplicate ack after the verdict is ignored");
        assertEquals(verdict, sent.observer.evaluate(sent.connection, sent.op, after.read(), START + 3));

        // A conflicting S32(false) before any verdict invalidates instead of arming rejection.
        Sent conflict = new Sent(before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16, 6);
        assertTrue(conflict.observer.confirmed(conflict.connection, 7, 6, true));
        assertFalse(conflict.observer.confirmed(conflict.connection, 7, 6, false));
        assertEquals(ClickReceiptObserver.State.INVALID, conflict.observer.state());
        assertNull(conflict.observer.evaluate(conflict.connection, conflict.op, after.read(), START + 1));

        // Foreign C0E and manual clicks never bind to the armed op.
        ClickReceiptObserver observer = new ClickReceiptObserver(TIMEOUT);
        Object conn = new Object();
        ClickOp op = op("manual", before, 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);
        assertTrue(observer.arm(conn, op, before.read(), START));
        assertFalse(observer.sent(new Object(), 7, 0, 0, 0, 1), "foreign connection C0E is ignored");
        assertFalse(observer.sent(conn, 7, 1, 0, 0, 1), "foreign slot C0E is ignored");
        assertFalse(observer.sent(conn, 7, 0, 1, 0, 1), "foreign button C0E is ignored");
        assertFalse(observer.sent(conn, 7, 0, 0, 1, 1), "foreign mode C0E is ignored");
        assertFalse(observer.sent(conn, 8, 0, 0, 0, 1), "foreign window C0E is ignored");
        assertEquals(ClickReceiptObserver.State.ARMED, observer.state());
        assertTrue(observer.sent(conn, 7, 0, 0, 0, 5), "the bridge-like C0E binds");
        assertFalse(observer.sent(conn, 7, 0, 0, 0, 6), "a second/manual C0E in the same slot never rebinds");
        assertEquals(5, observer.actionNumber());
        assertFalse(observer.confirmed(conn, 7, 6, true), "manual action ack is ignored");
        assertTrue(observer.confirmed(conn, 7, 5, true));
        assertEquals(16, observer.evaluate(conn, op, after.read(), START + 1).acceptedCount());
    }
}
