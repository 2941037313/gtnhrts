package com.gtnhrts.rts.autocore.window;

import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure per-session window state machine (main-thread only, not thread-safe). It reads no world,
 * sends no packets and never clicks or closes: P041 executes its decisions and builds receipts.
 */
public final class WindowProtocol {
    private static final String CODE_PREFIX = "RTS-INT-";
    private static final String KEY_PREFIX = "rts.automation.windowproto.code.";
    private static final Set<String> TRIGGERS = Set.of("player_takeover", "esc", "ui_open", "pause", "emergency");
    private static final Set<SlotRole> RESTORE_ROLES = Set.of(SlotRole.PLAYER, SlotRole.HOTBAR, SlotRole.NORMAL);
    private static final Set<SlotRole> PLACE_ROLES = Set.of(SlotRole.PLAYER, SlotRole.HOTBAR, SlotRole.NORMAL, SlotRole.CRAFT_IN);

    private final WindowProtocolConfig config;
    private WindowPhase phase = WindowPhase.IDLE;
    private long openSeq;
    private OpenAttempt attempt;
    private WindowIdentity confirmedIdentity;
    private WindowSnapshot latestSnapshot;
    private long openedAtTick = -1L;
    private long lastSentTick = -1L;
    private boolean awaitingRead;
    private String failureCode;
    private String yieldTrigger;
    private CloseReason closeReason;
    private final Map<String, ClickLedgerEntry> ledger = new LinkedHashMap<>();
    private final Set<String> authorizedUnsentOps = new HashSet<>();
    private final Set<String> settledOps = new HashSet<>();

    public WindowProtocol(long initialOpenSeq, WindowProtocolConfig config) {
        if (initialOpenSeq < 0L) throw new IllegalArgumentException("initialOpenSeq must be >= 0");
        this.openSeq = initialOpenSeq;
        this.config = Objects.requireNonNull(config, "config");
    }

    public WindowPhase phase() { return phase; }
    public long openSeq() { return openSeq; }
    public WindowIdentity identity() { return confirmedIdentity; }
    public OpenPolicy policy() { return attempt == null ? null : attempt.policy(); }
    public OpenAttempt attempt() { return attempt; }
    public WindowSnapshot latestSnapshot() { return latestSnapshot; }
    public List<ClickLedgerEntry> ledger() { return List.copyOf(ledger.values()); }
    public long openedAtTick() { return openedAtTick; }
    public String failureCode() { return failureCode; }
    public String yieldTrigger() { return yieldTrigger; }

    private static String code(String number) { return CODE_PREFIX + number; }
    private static String key(String code) { return code == null ? null : KEY_PREFIX + code.substring(code.length() - 3); }
    private static void args(boolean valid, String message) { if (!valid) throw new IllegalArgumentException(message); }
    private static String norm(String token) { return token == null ? "" : token; }
    private static boolean trusted(Observation observation) {
        return observation.confidence() == Confidence.CONFIRMED || observation.confidence() == Confidence.OBSERVED;
    }
    private static boolean synced(WindowSnapshot snapshot) {
        return snapshot.fullySynced() && trusted(snapshot.observation());
    }
    private boolean fresh(WindowSnapshot snapshot, long tick) {
        long observed = snapshot.observation().observedAtTick();
        return observed >= attempt.startedAtTick() && observed <= tick;
    }
    private boolean identityMatches(WindowSnapshot snapshot) {
        WindowIdentity id = snapshot.identity();
        return id.target().equals(attempt.target().pos())
                && id.containerType().equals(attempt.target().expectedType())
                && id.windowId() > 0
                && (confirmedIdentity == null || id.windowId() == confirmedIdentity.windowId())
                && id.openSeq() == attempt.openSeq()
                && id.slotCount() > 0
                && id.slotCount() == snapshot.slots().size()
                && id.layoutDigest().equals(attempt.expectedLayoutDigest());
    }

    private WindowReadDecision failedRead(String number, WindowSnapshot snapshot, boolean fresh, boolean matched, boolean syncedFlag) {
        phase = WindowPhase.FAILED;
        failureCode = code(number);
        awaitingRead = false;
        authorizedUnsentOps.clear();
        latestSnapshot = snapshot;
        return new WindowReadDecision(phase, false, fresh, matched, syncedFlag, snapshot.identity(), failureCode, key(failureCode));
    }
    private WindowReadDecision ignoredRead(WindowSnapshot snapshot, boolean fresh, boolean matched, boolean syncedFlag) {
        String c = code("007");
        return new WindowReadDecision(phase, false, fresh, matched, syncedFlag, snapshot.identity(), c, key(c));
    }

    public WindowOpenDecision beginOpen(InteractionTarget target, OpenPolicy policy, String expectedLayoutDigest, long tick) {
        args(target != null && policy != null && expectedLayoutDigest != null, "beginOpen arguments must not be null");
        args(tick >= 0L, "tick must be >= 0");
        if (phase != WindowPhase.IDLE) throw new IllegalStateException("beginOpen is only allowed in IDLE");
        if (target.expectedType().isEmpty() || expectedLayoutDigest.isEmpty()) {
            phase = WindowPhase.FAILED;
            failureCode = code("016");
            return new WindowOpenDecision(phase, openSeq, 0, false, failureCode, key(failureCode));
        }
        if (openSeq == Long.MAX_VALUE) throw new IllegalStateException("openSeq exhausted");
        openSeq++;
        attempt = new OpenAttempt(openSeq, target, policy, expectedLayoutDigest, tick, 1);
        phase = WindowPhase.OPENING;
        confirmedIdentity = null;
        latestSnapshot = null;
        openedAtTick = -1L;
        lastSentTick = -1L;
        awaitingRead = false;
        failureCode = null;
        yieldTrigger = null;
        closeReason = null;
        ledger.clear();
        authorizedUnsentOps.clear();
        settledOps.clear();
        return new WindowOpenDecision(phase, openSeq, 1, false, null, null);
    }

    public WindowTickDecision tick(long tick) {
        args(tick >= 0L, "tick must be >= 0");
        if (phase != WindowPhase.OPENING) return new WindowTickDecision(phase, false, openSeq, null, null);
        OpenPolicy p = attempt.policy();
        boolean syncExpired = openedAtTick >= 0L && tick - openedAtTick > p.syncTimeoutTicks();
        boolean openExpired = openedAtTick < 0L && tick - attempt.startedAtTick() > p.openTimeoutTicks();
        if (!syncExpired && !openExpired) return new WindowTickDecision(phase, false, openSeq, null, null);
        if (attempt.attemptNumber() < p.maxOpenAttempts() && openSeq < Long.MAX_VALUE) {
            openSeq++;
            attempt = new OpenAttempt(openSeq, attempt.target(), p, attempt.expectedLayoutDigest(), tick, attempt.attemptNumber() + 1);
            openedAtTick = -1L;
            confirmedIdentity = null;
            latestSnapshot = null;
            awaitingRead = false;
            lastSentTick = -1L;
            authorizedUnsentOps.clear();
            return new WindowTickDecision(phase, true, openSeq, null, null);
        }
        phase = WindowPhase.FAILED;
        failureCode = code("004");
        awaitingRead = false;
        authorizedUnsentOps.clear();
        return new WindowTickDecision(phase, false, openSeq, failureCode, key(failureCode));
    }

    public WindowReadDecision onSnapshot(WindowSnapshot snapshot, long tick) {
        args(snapshot != null, "snapshot must not be null");
        args(tick >= 0L, "tick must be >= 0");
        if (phase == WindowPhase.OPENING) {
            WindowIdentity id = snapshot.identity();
            if (id.windowId() == 0) {
                String c = code("004");
                return new WindowReadDecision(phase, false, false, false, false, id, c, key(c));
            }
            boolean f = fresh(snapshot, tick);
            if (id.openSeq() > attempt.openSeq()) return failedRead("005", snapshot, f, false, false);
            if (!f) return ignoredRead(snapshot, false, false, false);
            if (id.openSeq() < attempt.openSeq()) return ignoredRead(snapshot, true, false, false);
            boolean matched = identityMatches(snapshot);
            boolean s = matched && synced(snapshot);
            if (!matched) return failedRead("005", snapshot, true, false, false);
            if (openedAtTick < 0L) openedAtTick = tick;
            if (!s) return ignoredRead(snapshot, true, true, false);
            confirmedIdentity = id;
            latestSnapshot = snapshot;
            phase = WindowPhase.CONFIRMED;
            awaitingRead = false;
            failureCode = null;
            return new WindowReadDecision(phase, true, true, true, true, id, null, null);
        }
        if (phase == WindowPhase.CONFIRMED) {
            WindowIdentity id = snapshot.identity();
            if (id.windowId() == 0) return failedRead("006", snapshot, fresh(snapshot, tick), false, false);
            boolean matched = identityMatches(snapshot);
            if (!matched) return failedRead("005", snapshot, fresh(snapshot, tick), false, false);
            boolean f = fresh(snapshot, tick);
            boolean s = synced(snapshot);
            if (!f) return new WindowReadDecision(phase, false, false, true, s, id, code("007"), key(code("007")));
            latestSnapshot = snapshot;
            if (awaitingRead && snapshot.observation().observedAtTick() >= lastSentTick) awaitingRead = false;
            String c = s ? null : code("007");
            return new WindowReadDecision(phase, s, true, true, s, id, c, key(c));
        }
        return new WindowReadDecision(phase, false, false, false, false, snapshot.identity(), null, null);
    }

    public WindowReadDecision onWindowLost(long tick) {
        args(tick >= 0L, "tick must be >= 0");
        if (phase == WindowPhase.CONFIRMED || phase == WindowPhase.OPENING || phase == WindowPhase.CLOSING) {
            phase = WindowPhase.FAILED;
            failureCode = code("006");
            awaitingRead = false;
            authorizedUnsentOps.clear();
        }
        String c = code("006");
        return new WindowReadDecision(phase, false, false, false, false, confirmedIdentity, c, key(c));
    }

    private ClickDecision denied(ClickOp op, String number) {
        String c = code(number);
        return new ClickDecision(false, false, c, key(c), op.opId(), op.expectedWindow());
    }
    private WindowSlot slotAt(WindowSnapshot snapshot, int index) {
        for (WindowSlot slot : snapshot.slots()) if (slot.index() == index) return slot;
        return null;
    }

    public ClickDecision authorizeClick(ClickOp op, long tick) {
        args(op != null, "op must not be null");
        args(tick >= 0L, "tick must be >= 0");
        ClickLedgerEntry existing = ledger.get(op.opId());
        if (existing != null) {
            String c = code("018");
            return new ClickDecision(false, true, c, key(c), op.opId(), op.expectedWindow());
        }
        if (ledger.size() >= config.maxTrackedOps()) return denied(op, "018");
        ledger.put(op.opId(), new ClickLedgerEntry(op.opId(), false, ClickStatus.NOT_SENT, 0, tick));
        if (phase == WindowPhase.YIELDED) return denied(op, "011");
        if (phase == WindowPhase.FAILED) return denied(op, failureCode == null ? "004" : failureCode.substring(CODE_PREFIX.length()));
        if (phase != WindowPhase.CONFIRMED) {
            return denied(op, phase == WindowPhase.CLOSING || phase == WindowPhase.CLOSED ? "006" : "004");
        }
        if (awaitingRead) return denied(op, "007");
        WindowSnapshot snapshot = latestSnapshot;
        if (snapshot == null || confirmedIdentity == null || !op.expectedWindow().equals(confirmedIdentity)
                || !snapshot.identity().equals(confirmedIdentity)) return denied(op, "005");
        WindowSlot slot = slotAt(snapshot, op.slot());
        if (slot == null) return denied(op, "005");
        if (slot.count() != op.expectedCount() || !norm(slot.itemToken()).equals(norm(op.expectedItemToken()))) return denied(op, "007");
        if (!synced(snapshot) || !fresh(snapshot, tick)) return denied(op, "007");
        ClickKind kind = op.kind();
        boolean buttonOk = switch (kind) {
            case PICKUP, PLACE, DROP -> op.button() == 0 || op.button() == 1;
            case QUICK_MOVE, PICKUP_ALL -> op.button() == 0;
            case SWAP_HOTBAR -> op.button() >= 0 && op.button() <= 8;
        };
        if (!buttonOk) return denied(op, "008");
        if ((kind == ClickKind.PICKUP || kind == ClickKind.QUICK_MOVE || kind == ClickKind.DROP || kind == ClickKind.PICKUP_ALL)
                && slot.count() <= 0) return denied(op, "008");
        if (kind == ClickKind.PLACE) {
            CursorView cursor = snapshot.cursor();
            if (cursor.count() <= 0 || !PLACE_ROLES.contains(slot.role()) || slot.maxStack() <= 0
                    || slot.count() >= slot.maxStack()
                    || (slot.count() > 0 && !norm(slot.itemToken()).equals(norm(cursor.itemToken())))) return denied(op, "008");
        }
        authorizedUnsentOps.add(op.opId());
        return new ClickDecision(true, false, null, null, op.opId(), op.expectedWindow());
    }

    public boolean markSent(String opId, long tick) {
        args(opId != null && !opId.isEmpty(), "opId");
        args(tick >= 0L, "tick must be >= 0");
        if (phase != WindowPhase.CONFIRMED || !authorizedUnsentOps.contains(opId)) return false;
        ClickLedgerEntry entry = ledger.get(opId);
        if (entry == null || entry.sent()) return false;
        ledger.put(opId, new ClickLedgerEntry(opId, true, ClickStatus.UNKNOWN, 0, tick));
        authorizedUnsentOps.remove(opId);
        lastSentTick = tick;
        awaitingRead = true;
        return true;
    }

    public boolean recordResult(String opId, ClickStatus status, int acceptedCount, long tick) {
        args(opId != null && !opId.isEmpty(), "opId");
        args(acceptedCount >= 0, "acceptedCount must be >= 0");
        args(tick >= 0L, "tick must be >= 0");
        if (status == null || status == ClickStatus.NOT_SENT) return false;
        ClickLedgerEntry entry = ledger.get(opId);
        if (entry == null || !entry.sent() || settledOps.contains(opId)) return false;
        int recordedCount = status == ClickStatus.ACCEPTED || status == ClickStatus.PARTIAL ? acceptedCount : 0;
        ledger.put(opId, new ClickLedgerEntry(opId, true, status, recordedCount, tick));
        settledOps.add(opId);
        return true;
    }

    private List<CursorRestoreStep> restorePlan(WindowSnapshot snapshot, boolean limitSteps) {
        CursorView cursor = snapshot.cursor();
        if (cursor.count() == 0) return List.of();
        String token = norm(cursor.itemToken());
        int remaining = cursor.count();
        List<WindowSlot> slots = new ArrayList<>(snapshot.slots());
        slots.sort(Comparator.comparingInt(WindowSlot::index));
        List<CursorRestoreStep> plan = new ArrayList<>();
        for (int group = 0; group < 4 && remaining > 0; group++) {
            for (WindowSlot slot : slots) {
                if (remaining == 0) break;
                boolean playerRole = slot.role() == SlotRole.PLAYER || slot.role() == SlotRole.HOTBAR;
                if (!RESTORE_ROLES.contains(slot.role())) continue;
                if (playerRole != (group <= 1)) continue;
                boolean sameKey = group == 0 || group == 2;
                if (sameKey) {
                    if (slot.count() <= 0 || !norm(slot.itemToken()).equals(token) || slot.count() >= slot.maxStack() || slot.maxStack() <= 0) continue;
                } else {
                    if (slot.count() != 0 || !norm(slot.itemToken()).isEmpty() || slot.maxStack() <= 0) continue;
                }
                int capacity = slot.maxStack() - slot.count();
                if (capacity <= 0) continue;
                int amount = Math.min(remaining, capacity);
                plan.add(new CursorRestoreStep(slot.index(), slot.role(), amount, slot.maxStack()));
                remaining -= amount;
            }
        }
        if (remaining > 0) return null;
        if (limitSteps && plan.size() > config.maxCursorSteps()) return null;
        return List.copyOf(plan);
    }

    private boolean cursorBlocked(WindowSnapshot snapshot) {
        return snapshot != null && snapshot.cursor().count() > 0 && restorePlan(snapshot, true) == null;
    }

    public WindowCloseDecision close(CloseReason reason, long tick) {
        args(reason != null, "reason must not be null");
        args(tick >= 0L, "tick must be >= 0");
        if (phase == WindowPhase.CLOSING || phase == WindowPhase.CLOSED) {
            return new WindowCloseDecision(CloseStatus.ALREADY_CLOSED, false, false, null, null, List.of());
        }
        if (phase != WindowPhase.CONFIRMED) {
            return new WindowCloseDecision(CloseStatus.NOT_OWNED, false, false, null, null, List.of());
        }
        WindowSnapshot snapshot = latestSnapshot;
        if (snapshot == null) return new WindowCloseDecision(CloseStatus.CURSOR_PENDING, false, false, code("007"), key(code("007")), List.of());
        WindowIdentity id = snapshot.identity();
        if (id.windowId() == 0) {
            phase = WindowPhase.FAILED; failureCode = code("006"); awaitingRead = false; authorizedUnsentOps.clear();
            return new WindowCloseDecision(CloseStatus.WRONG_WINDOW, false, false, failureCode, key(failureCode), List.of());
        }
        if (!id.equals(confirmedIdentity)) {
            phase = WindowPhase.FAILED; failureCode = code("005"); awaitingRead = false; authorizedUnsentOps.clear();
            return new WindowCloseDecision(CloseStatus.WRONG_WINDOW, false, false, failureCode, key(failureCode), List.of());
        }
        boolean freshForClose = !awaitingRead && fresh(snapshot, tick)
                && (lastSentTick < 0L || snapshot.observation().observedAtTick() >= lastSentTick);
        if (!freshForClose || !synced(snapshot)) {
            return new WindowCloseDecision(CloseStatus.CURSOR_PENDING, false, snapshot.cursor().count() > 0,
                    code("007"), key(code("007")), List.of());
        }
        if (snapshot.cursor().count() > 0) {
            List<CursorRestoreStep> plan = restorePlan(snapshot, true);
            if (plan == null) {
                return new WindowCloseDecision(CloseStatus.CURSOR_PENDING, false, true,
                        code("010"), key(code("010")), List.of());
            }
            return new WindowCloseDecision(CloseStatus.CURSOR_PENDING, false, true, null, null, plan);
        }
        phase = WindowPhase.CLOSING;
        closeReason = reason;
        awaitingRead = false;
        authorizedUnsentOps.clear();
        return new WindowCloseDecision(CloseStatus.CLOSED, true, false, null, null, List.of());
    }

    public WindowCloseDecision onClosed(long tick, CursorView cursor) {
        args(tick >= 0L, "tick must be >= 0");
        args(cursor != null, "cursor must not be null");
        if (phase != WindowPhase.CLOSING) {
            CloseStatus status = phase == WindowPhase.CLOSED ? CloseStatus.ALREADY_CLOSED : CloseStatus.NOT_OWNED;
            return new WindowCloseDecision(status, false, false, null, null, List.of());
        }
        phase = WindowPhase.CLOSED;
        awaitingRead = false;
        authorizedUnsentOps.clear();
        if (cursor.count() > 0) {
            return new WindowCloseDecision(CloseStatus.CLOSED, false, true, code("010"), key(code("010")), List.of());
        }
        return new WindowCloseDecision(CloseStatus.CLOSED, false, false, null, null, List.of());
    }

    public WindowYieldDecision yieldToPlayer(String trigger, long tick) {
        args(trigger != null && TRIGGERS.contains(trigger), "unknown yield trigger");
        args(tick >= 0L, "tick must be >= 0");
        boolean active = phase == WindowPhase.OPENING || phase == WindowPhase.CONFIRMED || phase == WindowPhase.CLOSING;
        boolean aborted = false;
        for (String opId : authorizedUnsentOps) {
            ClickLedgerEntry entry = ledger.get(opId);
            if (entry != null) { aborted = true; break; }
        }
        for (ClickLedgerEntry entry : ledger.values()) {
            if (entry.sent() && !settledOps.contains(entry.opId())) { aborted = true; break; }
        }
        boolean cursorPending = latestSnapshot != null && latestSnapshot.cursor().count() > 0;
        boolean cursorBlocked = cursorBlocked(latestSnapshot);
        if (active) {
            phase = WindowPhase.YIELDED;
            yieldTrigger = trigger;
            awaitingRead = false;
            authorizedUnsentOps.clear();
        }
        String c = cursorBlocked ? code("010") : null;
        return new WindowYieldDecision(phase, trigger, aborted, cursorPending, cursorBlocked, c, key(c));
    }
}
