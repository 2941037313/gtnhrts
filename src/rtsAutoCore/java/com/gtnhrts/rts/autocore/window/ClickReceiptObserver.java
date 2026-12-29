package com.gtnhrts.rts.autocore.window;

import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowSlot;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded, read-only observer for one vanilla click transaction. It compares the C0E that was sent
 * with the server S32/S30/S2F replies and a main-thread readback supplied by the caller; it never
 * reads a world, sends packets, replays a click or promotes client prediction to a confirmation.
 *
 * <p>Verdicts are fail-closed:
 * <ul>
 *   <li>{@code ACCEPTED} requires the S32(true) acknowledgement for the exact action number that the
 *       armed C0E carried, plus a readback matching the click's expected effect on the clicked slot
 *       and cursor. Crafting result slots may be refilled by the server after a pickup/quick-move,
 *       so both "emptied" and "refilled to the same stack" are accepted there.</li>
 *   <li>{@code PARTIAL} requires the same S32(true) acknowledgement but only a partial movement that
 *       is still consistent with the expected effect (for example a shift-click that moved fewer
 *       items because the destination filled up). The caller must resynchronise before continuing.</li>
 *   <li>{@code REJECTED} is reported only after the full vanilla rejection resync sequence was seen:
 *       S32(false) for the armed action, then S30 for the armed window (whole window), then
 *       S2F(-1, -1) (cursor). A lone S32(false), an S30 without the cursor update, or a resync for a
 *       different window is never a rejection verdict.</li>
 * </ul>
 *
 * <p>Any connection switch, window switch (S30/S2F for another window, or a readback carrying a
 * different window id) or elapsed timeout invalidates the armed action permanently: once invalidated
 * it can never produce ACCEPTED/PARTIAL/REJECTED. Timeouts are evaluated by the caller's tick; the
 * observer itself has no clock and no side effects. It is safe to call from packet handlers and the
 * client thread because every method is synchronized and only compares already-observed values.
 */
public final class ClickReceiptObserver {
    /** Default matches {@code WindowExecutorPolicy.defaults().clickTimeoutTicks()}. */
    public static final long DEFAULT_TIMEOUT_TICKS = 20L;
    private static final int PLAYER_WINDOW_TAIL = 36;

    /** Immutable main-thread view of one window: slot list and cursor at a single tick. */
    public record Readback(int windowId, List<WindowSlot> slots, CursorView cursor) {
        public Readback {
            if (windowId < 0) throw new IllegalArgumentException("windowId must be >= 0");
            slots = List.copyOf(Objects.requireNonNull(slots, "slots"));
            Objects.requireNonNull(cursor, "cursor");
        }
    }

    /** Terminal observation; only ACCEPTED/PARTIAL/REJECTED are ever produced. */
    public record Verdict(ClickStatus status, int acceptedCount, String detail) {
        public Verdict {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(detail, "detail");
            if (status != ClickStatus.ACCEPTED && status != ClickStatus.PARTIAL && status != ClickStatus.REJECTED) {
                throw new IllegalArgumentException("only terminal click outcomes are verdicts");
            }
            if (status == ClickStatus.REJECTED) {
                if (acceptedCount != 0) throw new IllegalArgumentException("rejected verdict carries no accepted count");
            } else if (acceptedCount <= 0) {
                throw new IllegalArgumentException("accepted/partial verdict needs a positive count");
            }
        }
    }

    /** Observable lifecycle state; {@link #IDLE}/{@link #INVALID} never yield a verdict. */
    public enum State { IDLE, ARMED, SENT, REJECTED, VERDICT, INVALID }

    private final long timeoutTicks;
    private State state = State.IDLE;
    private Object connection;
    private ClickOp op;
    private Readback baseline;
    private long armedTick = -1L;
    private int actionNumber = -1;
    private boolean acceptedAck;
    private boolean rejectedAck;
    private boolean windowResync;
    private boolean cursorResync;
    private boolean sawSlotSync;
    private Verdict verdict;

    public ClickReceiptObserver() {
        this(DEFAULT_TIMEOUT_TICKS);
    }

    public ClickReceiptObserver(long timeoutTicks) {
        if (timeoutTicks <= 0L) throw new IllegalArgumentException("timeoutTicks must be > 0");
        this.timeoutTicks = timeoutTicks;
    }

    /**
     * Arms exactly one click. The baseline readback must describe the same positive window id and
     * contain the clicked slot in the state the op expects; otherwise nothing is armed and false is
     * returned so the caller fails closed without sending a packet.
     */
    public synchronized boolean arm(Object connection, ClickOp op, Readback baseline, long tick) {
        Objects.requireNonNull(op, "op");
        Objects.requireNonNull(baseline, "baseline");
        if (connection == null || tick < 0L) return false;
        if (inFlight() && !expired(tick)) return false;
        int windowId = op.expectedWindow().windowId();
        int windowSlots = op.expectedWindow().slotCount();
        if (windowId <= 0 || windowSlots <= 0) return false;
        if (baseline.windowId() != windowId || baseline.slots().size() != windowSlots) return false;
        WindowSlot slot = slotAt(baseline.slots(), op.slot());
        if (slot == null || slot.count() != op.expectedCount()
                || !norm(slot.itemToken()).equals(norm(op.expectedItemToken()))) {
            return false;
        }
        if (op.kind() == ClickKind.PLACE && baseline.cursor().count() <= 0) return false;
        reset();
        this.connection = connection;
        this.op = op;
        this.baseline = baseline;
        this.armedTick = tick;
        this.state = State.ARMED;
        return true;
    }

    /**
     * Observes a C0E sent by the bridge dispatch for the armed op. Foreign clicks (different
     * connection, window, slot, button, mode or a second action number) are ignored and never become
     * this receipt; a manual click can therefore not feed an automation receipt.
     */
    public synchronized boolean sent(Object connection, int windowId, int slot, int button, int mode, int actionNumber) {
        if (state != State.ARMED || this.op == null || connection != this.connection) return false;
        if (windowId != this.op.expectedWindow().windowId() || slot != this.op.slot()
                || button != this.op.button() || mode != modeFor(this.op.kind())) return false;
        this.actionNumber = actionNumber;
        this.state = State.SENT;
        return true;
    }

    /** Observes S32 for the armed action. A conflicting second acknowledgement invalidates. */
    public synchronized boolean confirmed(Object connection, int windowId, int actionNumber, boolean accepted) {
        if (this.op == null || connection != this.connection || windowId != this.op.expectedWindow().windowId()) return false;
        if (state == State.REJECTED) {
            if (!accepted) return true;
            invalidateLocked();
            return false;
        }
        if (state != State.SENT || actionNumber != this.actionNumber) return false;
        if (accepted) {
            if (rejectedAck) { invalidateLocked(); return false; }
            acceptedAck = true;
            return true;
        }
        if (acceptedAck) { invalidateLocked(); return false; }
        rejectedAck = true;
        windowResync = false;
        cursorResync = false;
        state = State.REJECTED;
        return true;
    }

    /** Observes S30 (whole window). Rejection requires it for the armed window before the cursor S2F. */
    public synchronized boolean windowItems(Object connection, int windowId, int slotCount) {
        if (this.op == null || connection != this.connection || state != State.SENT && state != State.REJECTED) return false;
        int expected = this.op.expectedWindow().slotCount();
        if (windowId != this.op.expectedWindow().windowId() || slotCount != expected) {
            invalidateLocked();
            return false;
        }
        if (state == State.REJECTED) windowResync = true;
        return true;
    }

    /**
     * Observes S2F. Cursor updates use windowId -1 / slot -1; slot updates for the armed window are
     * accepted as evidence but do not decide acceptance on their own. Any S2F for another window or
     * for the player inventory (window 0) is a window switch and invalidates the armed action.
     */
    public synchronized boolean setSlot(Object connection, int windowId, int slot, int count) {
        if (this.op == null || connection != this.connection || state != State.SENT && state != State.REJECTED) return false;
        if (windowId == -1 && slot == -1) {
            if (state == State.REJECTED && windowResync) cursorResync = true;
            return true;
        }
        if (windowId == this.op.expectedWindow().windowId() && slot >= 0 && slot < this.op.expectedWindow().slotCount()) {
            if (count < 0) { invalidateLocked(); return false; }
            sawSlotSync = true;
            return true;
        }
        invalidateLocked();
        return false;
    }

    /**
     * Attempts to settle the armed op at {@code tick} using the supplied main-thread readback.
     * Returns null while still pending, when invalidated, when the readback is missing/inconsistent,
     * or when the timeout elapsed; the caller must then keep waiting or time the click out. A
     * terminal verdict is cached and returned unchanged for later calls for the same op.
     */
    public synchronized Verdict evaluate(Object connection, ClickOp op, Readback readback, long tick) {
        if (op == null || this.op == null || !this.op.equals(op)) return null;
        if (state == State.VERDICT) return connection == this.connection ? verdict : null;
        if (state == State.IDLE || state == State.INVALID) return null;
        if (connection != this.connection) {
            invalidateLocked();
            return null;
        }
        if (expired(tick)) {
            invalidateLocked();
            return null;
        }
        if (state == State.REJECTED) {
            if (acceptedAck || !rejectedAck || !windowResync || !cursorResync) return null;
            return finish(new Verdict(ClickStatus.REJECTED, 0, "rejected-resync"));
        }
        if (state != State.SENT || !acceptedAck) return null;
        if (readback == null || readback.windowId() != this.op.expectedWindow().windowId()) {
            if (readback != null && readback.windowId() != this.op.expectedWindow().windowId()) invalidateLocked();
            return null;
        }
        if (readback.slots().size() != this.op.expectedWindow().slotCount()) return null;
        Match match = match(this.op, baseline, readback);
        if (match == null || match.moved <= 0) return null;
        if (match.full) return finish(new Verdict(ClickStatus.ACCEPTED, match.moved, "accepted-readback"));
        return finish(new Verdict(ClickStatus.PARTIAL, match.moved, "partial-readback"));
    }

    /** Drops the current observation; safe to call on close/takeover/world exit. */
    public synchronized void invalidate() {
        invalidateLocked();
    }

    /** Drops the current observation and returns to IDLE. */
    public synchronized void reset() {
        state = State.IDLE;
        connection = null;
        op = null;
        baseline = null;
        armedTick = -1L;
        actionNumber = -1;
        acceptedAck = rejectedAck = windowResync = cursorResync = sawSlotSync = false;
        verdict = null;
    }

    public synchronized State state() {
        return state;
    }

    public synchronized boolean inFlight() {
        return state == State.ARMED || state == State.SENT || state == State.REJECTED;
    }

    public synchronized boolean awaitingReadback() {
        return state == State.SENT && acceptedAck;
    }

    public synchronized String armedOpId() {
        return op == null ? null : op.opId();
    }

    public synchronized int actionNumber() {
        return actionNumber;
    }

    public synchronized boolean sawSlotSync() {
        return sawSlotSync;
    }

    public long timeoutTicks() {
        return timeoutTicks;
    }

    private boolean expired(long tick) {
        return tick >= armedTick && armedTick >= 0L && tick - armedTick >= timeoutTicks;
    }

    private void invalidateLocked() {
        state = State.INVALID;
        acceptedAck = rejectedAck = windowResync = cursorResync = false;
        verdict = null;
    }

    private Verdict finish(Verdict result) {
        verdict = result;
        state = State.VERDICT;
        return result;
    }

    private static String norm(String token) {
        return token == null ? "" : token;
    }

    private static int modeFor(ClickKind kind) {
        return switch (kind) {
            case PICKUP, PLACE -> 0;
            case QUICK_MOVE -> 1;
            case SWAP_HOTBAR -> 2;
            case PICKUP_ALL -> 6;
            case DROP -> 4;
        };
    }

    private static WindowSlot slotAt(List<WindowSlot> slots, int index) {
        for (WindowSlot slot : slots) if (slot.index() == index) return slot;
        return null;
    }

    private static boolean same(WindowSlot left, WindowSlot right) {
        if (left == null || right == null) return false;
        return left.count() == right.count() && norm(left.itemToken()).equals(norm(right.itemToken()));
    }

    private record Match(int moved, boolean full) {
    }

    /**
     * Pure expected-effect comparison between the pre-click baseline and the readback. Returns null
     * when the readback does not match any state the vanilla click could consistently produce.
     */
    private static Match match(ClickOp op, Readback before, Readback after) {
        int windowSlots = op.expectedWindow().slotCount();
        if (before.windowId() != after.windowId() || before.slots().size() != windowSlots
                || after.slots().size() != windowSlots) return null;
        WindowSlot b = slotAt(before.slots(), op.slot());
        WindowSlot a = slotAt(after.slots(), op.slot());
        if (b == null || a == null || a.role() != b.role()) return null;
        CursorView c = before.cursor();
        CursorView ac = after.cursor();
        return switch (op.kind()) {
            case PICKUP -> pickup(op, b, a, c, ac);
            case PLACE -> place(op, b, a, c, ac);
            case QUICK_MOVE -> quickMove(op, before, after, b, a, c, ac, windowSlots);
            case SWAP_HOTBAR -> swapHotbar(op, before, after, b, a, c, ac, windowSlots);
            case PICKUP_ALL, DROP -> null;
        };
    }

    private static boolean sameToken(WindowSlot slot, String token) {
        return slot != null && norm(slot.itemToken()).equals(norm(token));
    }

    private static boolean cursorEquals(CursorView left, CursorView right) {
        // A zero-count cursor legitimately carries an empty item token regardless of what was held.
        if (left.count() != right.count()) return false;
        if (left.count() == 0) return true;
        return norm(left.itemToken()).equals(norm(right.itemToken()));
    }

    private static Match pickup(ClickOp op, WindowSlot b, WindowSlot a, CursorView c, CursorView ac) {
        int button = op.button();
        if (button != 0 && button != 1) return null;
        if (b.count() <= 0) return null;
        if (b.role() == SlotRole.OUTPUT) {
            // Crafting result: a pickup consumes one recipe input set, so the result slot may refill.
            if (c.count() != 0) return null;
            int taken = button == 0 ? b.count() : (b.count() + 1) / 2;
            if (taken <= 0) return null;
            if (!norm(ac.itemToken()).equals(norm(b.itemToken()))) return null;
            int moved = ac.count();
            if (moved <= 0 || moved > taken) return null;
            boolean empty = a.count() == 0;
            boolean refilled = a.count() == b.count() && sameToken(a, b.itemToken());
            if (!empty && !refilled) return null;
            return new Match(moved, moved == taken);
        }
        if (c.count() == 0) {
            int expected = button == 0 ? b.count() : (b.count() + 1) / 2;
            if (expected <= 0) return null;
            if (!norm(ac.itemToken()).equals(norm(b.itemToken()))) return null;
            int moved = ac.count();
            if (moved <= 0 || moved > expected) return null;
            int remaining = b.count() - moved;
            if (a.count() != remaining) return null;
            if (remaining > 0 && !sameToken(a, b.itemToken())) return null;
            return new Match(moved, moved == expected);
        }
        if (sameToken(b, c.itemToken())) {
            int wanted = button == 0 ? c.count() : 1;
            int capacity = Math.max(0, b.maxStack() - b.count());
            int expected = Math.min(wanted, capacity);
            if (expected <= 0) return null;
            if (!sameToken(a, b.itemToken()) || !sameToken(a, c.itemToken())) return null;
            int moved = c.count() - ac.count();
            if (moved <= 0 || moved > expected) return null;
            if (a.count() != b.count() + moved) return null;
            if (!cursorEquals(new CursorView(c.itemToken(), c.count() - moved), ac)) return null;
            return new Match(moved, moved == expected);
        }
        // Different cursor item: vanilla swaps cursor and slot when the cursor fits the slot limit.
        if (c.count() > b.maxStack()) return null;
        if (a.count() != c.count() || !norm(a.itemToken()).equals(norm(c.itemToken()))) return null;
        if (!cursorEquals(new CursorView(b.itemToken(), b.count()), ac)) return null;
        return new Match(Math.max(b.count(), c.count()), true);
    }

    private static Match place(ClickOp op, WindowSlot b, WindowSlot a, CursorView c, CursorView ac) {
        int button = op.button();
        if (button != 0 && button != 1) return null;
        if (c.count() <= 0) return null;
        if (b.role() == SlotRole.OUTPUT || b.role() == SlotRole.RESULT || b.role() == SlotRole.CRAFT_OUT) return null;
        if (b.count() == 0) {
            int wanted = button == 0 ? c.count() : 1;
            int expected = Math.min(wanted, b.maxStack());
            if (expected <= 0) return null;
            if (!sameToken(a, c.itemToken())) return null;
            int moved = a.count();
            if (moved <= 0 || moved > expected) return null;
            if (!cursorEquals(new CursorView(c.itemToken(), c.count() - moved), ac)) return null;
            return new Match(moved, moved == expected);
        }
        if (!sameToken(b, c.itemToken())) {
            // The executor protocol denies placing a different item on an occupied slot; a swap here is
            // not a valid place receipt.
            return null;
        }
        int capacity = Math.max(0, b.maxStack() - b.count());
        int wanted = button == 0 ? c.count() : 1;
        int expected = Math.min(wanted, capacity);
        if (expected <= 0) return null;
        if (!sameToken(a, b.itemToken())) return null;
        int moved = a.count() - b.count();
        if (moved <= 0 || moved > expected) return null;
        if (!cursorEquals(new CursorView(c.itemToken(), c.count() - moved), ac)) return null;
        return new Match(moved, moved == expected);
    }

    private static boolean playerSide(int windowSlot, int windowSlots) {
        return windowSlot >= windowSlots - PLAYER_WINDOW_TAIL && windowSlot < windowSlots;
    }

    private static Map<String, Long> tokenCounts(List<WindowSlot> slots, CursorView cursor) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (WindowSlot slot : slots) {
            if (slot.count() <= 0) continue;
            counts.merge(norm(slot.itemToken()), (long) slot.count(), Long::sum);
        }
        if (cursor.count() > 0) counts.merge(norm(cursor.itemToken()), (long) cursor.count(), Long::sum);
        return counts;
    }

    private static Match quickMove(ClickOp op, Readback before, Readback after, WindowSlot b, WindowSlot a,
            CursorView c, CursorView ac, int windowSlots) {
        if (op.button() != 0 || b.count() <= 0 || !cursorEquals(c, ac)) return null;
        if (b.role() == SlotRole.OUTPUT) {
            // Shift-clicked crafting result: result stack (or its refill) goes to the player inventory
            // while the grid consumes one recipe input set. A near-full player inventory can move
            // only part of the stack, leaving the remainder in the result slot (PARTIAL).
            boolean sameResult = sameToken(a, b.itemToken());
            boolean empty = a.count() == 0;
            boolean refilled = sameResult && a.count() == b.count();
            boolean remainder = sameResult && a.count() > 0 && a.count() < b.count();
            if (!empty && !refilled && !remainder) return null;
            long gain = 0L;
            for (int i = 0; i < windowSlots; i++) {
                if (i == op.slot() || !playerSide(i, windowSlots)) continue;
                WindowSlot base = slotAt(before.slots(), i);
                WindowSlot now = slotAt(after.slots(), i);
                if (base == null || now == null) return null;
                if (!sameToken(now, b.itemToken())) continue;
                long had = sameToken(base, b.itemToken()) ? base.count() : 0L;
                gain += Math.max(0L, now.count() - had);
            }
            if (gain <= 0L || gain > Integer.MAX_VALUE) return null;
            if (remainder && a.count() + gain != b.count()) return null;
            for (int i = 0; i < windowSlots; i++) {
                WindowSlot base = slotAt(before.slots(), i);
                if (base == null || base.role() != SlotRole.CRAFT_IN) continue;
                WindowSlot now = slotAt(after.slots(), i);
                if (now == null || now.count() > base.count()) return null;
            }
            return new Match((int) gain, !remainder);
        }
        if (a.count() > 0 && !sameToken(a, b.itemToken())) return null;
        int removed = b.count() - a.count();
        if (removed <= 0) return null;
        if (!tokenCounts(before.slots(), c).equals(tokenCounts(after.slots(), ac))) return null;
        return new Match(removed, a.count() == 0);
    }

    private static Match swapHotbar(ClickOp op, Readback before, Readback after, WindowSlot b, WindowSlot a,
            CursorView c, CursorView ac, int windowSlots) {
        int button = op.button();
        if (button < 0 || button > 8 || !cursorEquals(c, ac) || b.count() <= 0) return null;
        int hotbarSlot = windowSlots - 9 + button;
        if (hotbarSlot < 0 || hotbarSlot >= windowSlots || hotbarSlot == op.slot()) return null;
        WindowSlot hb = slotAt(before.slots(), hotbarSlot);
        WindowSlot ha = slotAt(after.slots(), hotbarSlot);
        if (hb == null || ha == null) return null;
        if (playerSide(op.slot(), windowSlots)) {
            if (!same(a, hb) || !same(ha, b)) return null;
            if (a.count() == 0 && ha.count() == 0) return null;
            return new Match(Math.max(b.count(), hb.count()), true);
        }
        if (b.role() == SlotRole.OUTPUT) {
            if (hb.count() != 0) return null;
            boolean empty = a.count() == 0;
            boolean refilled = a.count() == b.count() && sameToken(a, b.itemToken());
            if (!empty && !refilled) return null;
            if (!same(ha, b)) return null;
            return new Match(b.count(), true);
        }
        if (hb.count() == 0) {
            if (a.count() != 0 || !same(ha, b)) return null;
            return new Match(b.count(), true);
        }
        // Container-side swap with a non-empty hotbar: vanilla puts the hotbar stack into the first
        // empty inventory slot (hotbar order first, then main inventory) and the clicked stack into
        // the hotbar slot.
        int target = firstEmptyInventorySlot(before.slots(), windowSlots);
        if (target < 0 || target == op.slot() || target == hotbarSlot) return null;
        if (a.count() != 0 || !same(ha, b) || !same(slotAt(after.slots(), target), hb)) return null;
        for (int i = 0; i < windowSlots; i++) {
            if (i == op.slot() || i == hotbarSlot || i == target) continue;
            if (!same(slotAt(before.slots(), i), slotAt(after.slots(), i))) return null;
        }
        return new Match(Math.max(b.count(), hb.count()), true);
    }

    /** Vanilla InventoryPlayer.getFirstEmptyStack() order mapped to window slots (hotbar first). */
    private static int firstEmptyInventorySlot(List<WindowSlot> slots, int windowSlots) {
        for (int inventoryIndex = 0; inventoryIndex < 36; inventoryIndex++) {
            int windowSlot = inventoryIndex < 9
                    ? windowSlots - 9 + inventoryIndex
                    : windowSlots - PLAYER_WINDOW_TAIL + (inventoryIndex - 9);
            WindowSlot slot = slotAt(slots, windowSlot);
            if (slot != null && slot.count() == 0) return windowSlot;
        }
        return -1;
    }
}
