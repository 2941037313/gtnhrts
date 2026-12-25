package com.gtnhrts.rts.automation.interact;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.automation.interact.window.*;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

final class WindowExecutorContractTest {
    private static final class FakeBridge implements WindowGameBridge {
        final Supplier<Long> tick; boolean loaded = true; String containerType = "vanilla.chest"; long distanceMm = 800; boolean digestError;
        String digest = "layout-A"; boolean confirmOnOpen = true; long windowId = 7; boolean lost; boolean owned; long activeSeq; long activeWindowId;
        InteractionTarget target; int sentOps; int activations; int closedCount; long lag; final List<Long> sequences = new ArrayList<>();
        final List<WindowSlot> slots = new ArrayList<>(); CursorView cursor = new CursorView("", 0); final Deque<ClickOutcome> outcomes = new ArrayDeque<>();
        FakeBridge(Supplier<Long> tick) { this.tick = tick; slots.add(new WindowSlot(0, SlotRole.PLAYER, "minecraft:stone", 16, 64)); slots.add(new WindowSlot(1, SlotRole.PLAYER, "", 0, 64)); slots.add(new WindowSlot(2, SlotRole.PLAYER, "", 0, 64)); }
        @Override public Optional<TargetFacts> inspectTarget(InteractionTarget ignored) { return Optional.of(new TargetFacts(loaded, containerType, distanceMm)); }
        @Override public String layoutDigestFor(InteractionTarget ignored) { if (digestError) throw new IllegalStateException("layout unavailable"); return digest; }
        @Override public void activate(InteractionTarget t, long openSeq) { activations++; sequences.add(openSeq); target = t; activeSeq = openSeq;
            if (confirmOnOpen) { owned = true; lost = false; activeWindowId = windowId; } }
        @Override public WindowSnapshot readSnapshot(InteractionTarget t, long openSeq) {
            if (target == null) target = t; long now = tick.get(); boolean visible = owned && !lost;
            WindowIdentity id = visible ? new WindowIdentity(t.pos(), t.expectedType(), (int) activeWindowId, activeSeq, slots.size(), digest)
                    : new WindowIdentity(t.pos(), t.expectedType(), 0, 0, 0, "");
            return new WindowSnapshot(id, List.copyOf(slots), cursor, visible, new Observation(Math.max(0, now - lag), 1, "fake-window", visible ? com.gtnhrts.rts.api.world.Confidence.OBSERVED : com.gtnhrts.rts.api.world.Confidence.UNKNOWN));
        }
        @Override public void sendClick(ClickOp op) {
            sentOps++; ClickOutcome outcome = outcomes.peek();
            if (outcome != null && (op.kind() == ClickKind.PICKUP || op.kind() == ClickKind.PLACE)) {
                int slot = op.slot(); WindowSlot s = slots.get(slot); int n = Math.min(outcome.acceptedCount(), Math.min(s.count(), s.maxStack()));
                if (op.kind() == ClickKind.PLACE) {
                    int added = Math.min(outcome.acceptedCount(), Math.min(cursor.count(), s.maxStack() - s.count()));
                    slots.set(slot, new WindowSlot(slot, s.role(), cursor.itemToken(), s.count() + added, s.maxStack()));
                    cursor = new CursorView(added >= cursor.count() ? "" : cursor.itemToken(), cursor.count() - added);
                } else {
                    int taken = Math.min(outcome.acceptedCount(), s.count()); String tok = s.count() - taken == 0 ? "" : s.itemToken();
                    slots.set(slot, new WindowSlot(slot, s.role(), tok, s.count() - taken, s.maxStack()));
                    cursor = new CursorView(s.itemToken(), taken);
                }
            }
        }
        @Override public Optional<ClickOutcome> clickOutcome(ClickOp ignored) { return Optional.ofNullable(outcomes.poll()); }
        @Override public boolean windowOwnedBy(WindowIdentity identity) { return owned && !lost && identity.windowId() == activeWindowId; }
        @Override public void closeOwnedWindow(WindowIdentity identity) { closedCount++; owned = false; lost = true; }
    }
    private static final class FakeControl implements PlayerControl {
        boolean auto = true; long revision = 1;
        @Override public ControlOwner owner() { return auto ? ControlOwner.AUTO : ControlOwner.PLAYER; }
        @Override public Reason reason() { return Reason.NONE; }
        @Override public long sinceTick() { return 0; }
        @Override public boolean canAutoRun() { return auto; }
        @Override public PlayerControlState state() { return new PlayerControlState(owner(), Reason.NONE, 0, 1, auto ? new ControlLease(9, TaskId.of(new UUID(0, 1)), 0, revision) : null); }
        @Override public void requestPlayerOwnership(Reason reason, long tick) { auto = false; }
        @Override public void requestPause(Reason reason, long tick) { auto = false; }
        @Override public void requestResume(long tick) { }
        @Override public void requestEmergencyStop(long tick) { auto = false; }
        @Override public void requestAutoAfterPlayer(long tick) { }
        @Override public ControlLease acquireAuto(TaskId taskId, long tick) { return null; }
        @Override public boolean releaseAuto(ControlLease lease, long tick) { return false; }
    }
    private static final class H {
        final long[] clock = {100}; final FakeBridge bridge = new FakeBridge(() -> clock[0]); final FakeControl control = new FakeControl();
        final InteractionTarget target = new InteractionTarget(new WorldPos(0, new BlockPos(10, 64, 20)), BlockFace.NORTH, "vanilla.chest", Set.of(), 4500);
        final WorldQuery world = new WorldQuery() { public WorldSnapshot snapshot(ViewScope scope) { return null; } public long revision() { return 1; } };
        WindowExecutor executor; final WindowExecutorPolicy policy = WindowExecutorPolicy.defaults();
        H() { this(true); }
        H(boolean realDirectory) {
            StorageWindowDirectory directory = ref -> "chest-ref".equals(ref.id().value()) ? Optional.of(target) : Optional.empty();
            executor = new WindowExecutor(policy, bridge, directory, control, () -> clock[0], world);
        }
        WindowSessionRecord open() { return (WindowSessionRecord) executor.open(target, OpenPolicy.standard()); }
        WindowSessionRecord openTracked() { return open(); }
    }
    private static ClickOp pickup(WindowSessionRecord rec, String id) { return new ClickOp(id, rec.identity(), 0, ClickKind.PICKUP, 0, "minecraft:stone", 16); }
    @Test void openConfirmsOnlyExactServerIdentityAndRejectsUnsafeTargets() {
        H h = new H(); WindowSessionRecord rec = h.openTracked();
        assertEquals(SessionState.CONFIRMED, rec.state()); assertEquals(100L, rec.openedAtTick()); assertEquals(1, rec.openAttempts());
        WindowIdentity id = rec.identity(); assertEquals(h.target.pos(), id.target()); assertEquals("vanilla.chest", id.containerType()); assertEquals(7, id.windowId()); assertEquals(1, id.openSeq()); assertEquals(3, id.slotCount()); assertEquals("layout-A", id.layoutDigest());
        assertEquals(List.of(1L), h.bridge.sequences); assertTrue(h.executor.owns(rec));
        WindowSessionRecord conflict = (WindowSessionRecord) h.executor.open(h.target, OpenPolicy.standard()); assertEquals(SessionState.FAILED, conflict.state()); assertFalse(h.executor.owns(conflict)); assertEquals(1, h.bridge.activations, "active session conflict never sends another activation");
        assertSame(rec, h.executor.open(h.target, new OpenPolicy(100, 40, 3, true, true)));
        H noControl = new H(); noControl.control.auto = false; WindowSessionRecord denied = noControl.open(); assertEquals(SessionState.FAILED, denied.state()); assertEquals(0, noControl.bridge.activations);
        H unloaded = new H(); unloaded.bridge.loaded = false; assertEquals(SessionState.FAILED, unloaded.open().state()); assertEquals(0, unloaded.bridge.activations);
        H wrongType = new H(); wrongType.bridge.containerType = "drawer"; assertEquals(SessionState.FAILED, wrongType.open().state()); assertEquals(0, wrongType.bridge.activations);
        H far = new H(); far.bridge.distanceMm = 4501; assertEquals(SessionState.FAILED, far.open().state()); assertEquals(0, far.bridge.activations);
        H noLayout = new H(); noLayout.bridge.digestError = true; assertEquals(SessionState.FAILED, noLayout.open().state()); assertEquals(0, noLayout.bridge.activations);
    }
    @Test void predictedWindowIsNeverClickableAndOpenRetriesUseNewSequenceUntilBoundedFailure() {
        H h = new H(); h.bridge.confirmOnOpen = false; WindowSessionRecord rec = h.openTracked();
        assertEquals(SessionState.OPENING, rec.state()); assertEquals(0, rec.identity().windowId());
        ClickReceipt denied = h.executor.click(rec, pickup(rec, "pred-1")); assertEquals(ClickStatus.NOT_SENT, denied.status()); assertEquals(0, h.bridge.sentOps);
        h.clock[0] = 201; h.bridge.confirmOnOpen = true; h.executor.poll(201);
        assertEquals(SessionState.CONFIRMED, rec.state()); assertEquals(List.of(1L, 2L), h.bridge.sequences); assertEquals(2, rec.identity().openSeq()); assertEquals(2, rec.openAttempts());
        H exhausted = new H(); exhausted.bridge.confirmOnOpen = false; WindowSessionRecord stuck = exhausted.openTracked();
        exhausted.clock[0] = 201; exhausted.executor.poll(201); exhausted.clock[0] = 302; exhausted.executor.poll(302); exhausted.clock[0] = 404; exhausted.executor.poll(404);
        assertEquals(SessionState.FAILED, stuck.state()); assertEquals(List.of(1L, 2L, 3L), exhausted.bridge.sequences); assertEquals(3, exhausted.bridge.activations); assertEquals(0, exhausted.bridge.sentOps);
        assertEquals(ClickStatus.NOT_SENT, exhausted.executor.click(stuck, pickup(stuck, "late")).status());
    }
    @Test void mismatchOrWindowLossImmediatelyStopsClicksAndNeverTreatsOtherWindowAsTarget() {
        H h = new H(); WindowSessionRecord rec = h.openTracked(); h.clock[0] = 110; h.bridge.digest = "layout-B";
        h.executor.poll(110); assertEquals(SessionState.FAILED, rec.state());
        ClickReceipt denied = h.executor.click(rec, pickup(rec, "wrong-window")); assertEquals(ClickStatus.NOT_SENT, denied.status()); assertEquals(0, h.bridge.sentOps);
        H lost = new H(); WindowSessionRecord l = lost.openTracked(); lost.bridge.lost = true; lost.clock[0] = 111; lost.executor.poll(111);
        assertEquals(SessionState.FAILED, l.state()); assertEquals(ClickStatus.NOT_SENT, lost.executor.click(l, pickup(l, "lost")).status()); assertEquals(0, lost.bridge.sentOps);
    }
    @Test void takeoverYieldsInflightUnknownDoesNotReplayOrClosePlayerWindow() {
        H h = new H(); WindowSessionRecord rec = h.openTracked();
        ClickReceipt inFlight = h.executor.click(rec, pickup(rec, "inflight")); assertEquals(ClickStatus.UNKNOWN, inFlight.status()); assertEquals("RTS-INT-009", inFlight.diagnosticCode()); assertEquals(1, h.bridge.sentOps);
        h.clock[0] = 103; h.executor.abortPending(rec, "esc"); assertEquals(SessionState.YIELDED, rec.state());
        ClickReceipt replay = h.executor.click(rec, pickup(rec, "inflight")); assertEquals(ClickStatus.UNKNOWN, replay.status()); assertEquals("RTS-INT-018", replay.diagnosticCode()); assertEquals(1, h.bridge.sentOps);
        ClickReceipt fresh = h.executor.click(rec, pickup(rec, "after-takeover")); assertEquals(ClickStatus.NOT_SENT, fresh.status()); assertEquals("RTS-INT-011", fresh.diagnosticCode()); assertEquals(1, h.bridge.sentOps);
        CloseReceipt close = h.executor.close(rec, CloseReason.YIELD); assertEquals(CloseStatus.NOT_OWNED, close.status()); assertEquals(0, h.bridge.closedCount);
        WindowSessionRecord replacement = (WindowSessionRecord) h.executor.open(h.target, OpenPolicy.standard()); assertEquals(SessionState.CONFIRMED, replacement.state()); assertNotEquals(rec.sessionId(), replacement.sessionId()); assertEquals(2, h.bridge.activations);
    }
    @Test void acceptanceRequiresAdapterEvidenceAndReplayUsesStoredReceiptWithoutSecondPacket() {
        H h = new H(); WindowSessionRecord rec = h.openTracked(); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 5));
        ClickReceipt accepted = h.executor.click(rec, pickup(rec, "ok-1")); assertEquals(ClickStatus.ACCEPTED, accepted.status()); assertEquals(5, accepted.acceptedCount()); assertNull(accepted.diagnosticCode()); assertEquals(1, h.bridge.sentOps);
        assertEquals(11, h.bridge.slots.get(0).count()); assertEquals(5, h.bridge.cursor.count()); assertTrue(rec.receiptByOpId().containsKey("ok-1")); assertTrue(h.executor.evidence().stream().anyMatch(e -> e.opId().equals("ok-1") && e.status() == ClickStatus.ACCEPTED && e.tick() == 100));
        ClickReceipt replay = h.executor.click(rec, pickup(rec, "ok-1")); assertEquals(ClickStatus.ACCEPTED, replay.status()); assertEquals(5, replay.acceptedCount()); assertEquals("RTS-INT-018", replay.diagnosticCode()); assertEquals(1, h.bridge.sentOps);
        assertThrows(UnsupportedOperationException.class, () -> rec.receiptByOpId().clear());
        H noEvidence = new H(); WindowSessionRecord unknown = noEvidence.openTracked(); ClickReceipt r = noEvidence.executor.click(unknown, pickup(unknown, "none")); assertEquals(ClickStatus.UNKNOWN, r.status()); assertEquals("RTS-INT-009", r.diagnosticCode()); assertEquals(0, r.acceptedCount());
    }
    @Test void partialAndRejectedSetResyncUntilReadAndAreNeverReplayedAsSuccess() {
        H partial = new H(); WindowSessionRecord p = partial.openTracked(); partial.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.PARTIAL, 2));
        ClickReceipt pr = partial.executor.click(p, pickup(p, "part-1")); assertEquals(ClickStatus.PARTIAL, pr.status()); assertEquals(2, pr.acceptedCount()); assertEquals("RTS-INT-015", pr.diagnosticCode()); assertTrue(p.resyncRequired());
        ClickReceipt blocked = partial.executor.click(p, new ClickOp("part-2", p.identity(), 0, ClickKind.PICKUP, 0, "minecraft:stone", 14)); assertEquals(ClickStatus.NOT_SENT, blocked.status()); assertEquals("RTS-INT-007", blocked.diagnosticCode()); assertEquals(1, partial.bridge.sentOps);
        partial.executor.read(p); assertFalse(p.resyncRequired()); partial.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 2));
        ClickReceipt resumed = partial.executor.click(p, new ClickOp("part-3", p.identity(), 0, ClickKind.PICKUP, 0, "minecraft:stone", 14)); assertEquals(ClickStatus.ACCEPTED, resumed.status()); assertEquals(2, resumed.acceptedCount()); assertEquals(2, partial.bridge.sentOps);
        H reject = new H(); reject.clock[0] = 110; WindowSessionRecord r = reject.openTracked();
        reject.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.REJECTED, 0));
        ClickReceipt rejected = reject.executor.click(r, pickup(r, "rej")); assertEquals(ClickStatus.REJECTED, rejected.status()); assertEquals(0, rejected.acceptedCount()); assertEquals("RTS-INT-008", rejected.diagnosticCode()); assertEquals(1, reject.bridge.sentOps); assertTrue(r.resyncRequired());
    }
    @Test void timeoutExpiresOnlyByTickAndReplayStaysUnknownNoAutomaticResend() {
        H h = new H(); WindowSessionRecord rec = h.openTracked(); ClickReceipt sent = h.executor.click(rec, pickup(rec, "slow")); assertEquals(ClickStatus.UNKNOWN, sent.status()); assertEquals(1, h.bridge.sentOps);
        assertEquals(WindowExecutor.ReceiptPhase.PROVISIONAL, h.executor.receiptPhase(rec, "slow")); assertTrue(rec.isProvisional("slow")); assertEquals(Set.of("slow"), rec.provisionalOpIds());
        assertEquals(com.gtnhrts.rts.api.world.Confidence.UNKNOWN, sent.observed().confidence(), "provisional receipt is explicitly low-confidence, not a final observation");
        assertTrue(h.executor.evidence().stream().anyMatch(e -> e.opId().equals("slow") && e.provisional()));
        h.clock[0] = 119; h.executor.poll(119); assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("slow").status());
        h.clock[0] = 121; h.executor.poll(121); assertEquals(ClickStatus.TIMEOUT, rec.receiptByOpId().get("slow").status()); assertEquals("RTS-INT-009", rec.receiptByOpId().get("slow").diagnosticCode()); assertEquals(1, h.bridge.sentOps);
        assertEquals(WindowExecutor.ReceiptPhase.FINAL, h.executor.receiptPhase(rec, "slow")); assertFalse(rec.isProvisional("slow")); assertTrue(rec.provisionalOpIds().isEmpty());
        assertEquals(com.gtnhrts.rts.api.world.Confidence.OBSERVED, rec.receiptByOpId().get("slow").observed().confidence());
        ClickReceipt replay = h.executor.click(rec, pickup(rec, "slow")); assertEquals(ClickStatus.TIMEOUT, replay.status()); assertEquals("RTS-INT-018", replay.diagnosticCode()); assertEquals(1, h.bridge.sentOps);
        assertEquals(ClickStatus.TIMEOUT, rec.receiptByOpId().get("slow").status(), "terminal receipt never changes on replay or later poll");
        ClickReceipt beforeRead = h.executor.click(rec, pickup(rec, "new-before-read")); assertEquals(ClickStatus.NOT_SENT, beforeRead.status()); assertEquals("RTS-INT-007", beforeRead.diagnosticCode());
        h.clock[0] = 150; h.executor.poll(150); assertEquals(ClickStatus.TIMEOUT, rec.receiptByOpId().get("slow").status(), "terminal receipt remains fixed after later observation");
        h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 1)); h.executor.read(rec);
        ClickReceipt resumed = h.executor.click(rec, pickup(rec, "new-after-read")); assertEquals(ClickStatus.ACCEPTED, resumed.status()); assertEquals(2, h.bridge.sentOps);
    }
    @Test void lostWindowSettlesInflightAsUnknown006AndMarksFailed() {
        H h = new H(); WindowSessionRecord rec = h.openTracked(); assertEquals(ClickStatus.UNKNOWN, h.executor.click(rec, pickup(rec, "lost-inflight")).status());
        h.clock[0] = 110; h.bridge.lost = true; h.executor.poll(110); assertEquals(SessionState.FAILED, rec.state());
        ClickReceipt settled = rec.receiptByOpId().get("lost-inflight"); assertEquals(ClickStatus.UNKNOWN, settled.status()); assertEquals("RTS-INT-006", settled.diagnosticCode()); assertEquals(1, h.bridge.sentOps);
        assertEquals("RTS-INT-018", h.executor.click(rec, pickup(rec, "lost-inflight")).diagnosticCode());
        ClickReceipt newOp = h.executor.click(rec, pickup(rec, "after-loss")); assertEquals(ClickStatus.NOT_SENT, newOp.status()); assertEquals(1, h.bridge.sentOps);
    }
    @Test void closeRestoresCursorByLegalPlaceBeforeClosingAndBlocksWhenNoSpace() {
        H h = new H(); WindowSessionRecord rec = h.openTracked(); h.bridge.cursor = new CursorView("minecraft:stone", 5); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 5));
        CloseReceipt closed = h.executor.close(rec, CloseReason.NORMAL); assertEquals(CloseStatus.CLOSED, closed.status()); assertEquals(0, closed.cursor().count()); assertEquals(1, h.bridge.closedCount);
        assertEquals(SessionState.CLOSED, rec.state()); assertEquals(1, h.bridge.sentOps); assertEquals(21, h.bridge.slots.get(0).count()); assertEquals("", h.bridge.cursor.itemToken()); assertTrue(h.executor.evidence().stream().anyMatch(e -> e.opId().startsWith("restore-") && e.kind() == ClickKind.PLACE && e.status() == ClickStatus.ACCEPTED));
        CloseReceipt again = h.executor.close(rec, CloseReason.NORMAL); assertEquals(CloseStatus.ALREADY_CLOSED, again.status()); assertEquals(1, h.bridge.closedCount);
        H blocked = new H(); WindowSessionRecord b = blocked.openTracked(); blocked.bridge.cursor = new CursorView("minecraft:stone", 5);
        blocked.bridge.slots.set(0, new WindowSlot(0, SlotRole.PLAYER, "minecraft:stone", 64, 64)); blocked.bridge.slots.set(1, new WindowSlot(1, SlotRole.PLAYER, "minecraft:stone", 64, 64)); blocked.bridge.slots.set(2, new WindowSlot(2, SlotRole.PLAYER, "minecraft:stone", 64, 64));
        CloseReceipt pendingClose = blocked.executor.close(b, CloseReason.NORMAL); assertEquals(CloseStatus.CURSOR_PENDING, pendingClose.status()); assertEquals("RTS-INT-010", pendingClose.diagnosticCode()); assertEquals(0, blocked.bridge.closedCount); assertEquals(SessionState.CONFIRMED, b.state()); assertEquals(5, blocked.bridge.cursor.count());
    }
    @Test void openStorageUsesDirectoryStaleReadAndControlAreNeverBypassed() {
        H h = new H(); InteractionSession byRef = h.executor.openStorage(new StorageRef(new StorageId("chest-ref"), "vanilla.chest"), OpenPolicy.standard()); assertEquals(SessionState.CONFIRMED, byRef.state());
        InteractionSession missing = h.executor.openStorage(new StorageRef(new StorageId("unknown"), "vanilla.chest"), OpenPolicy.standard()); assertEquals(SessionState.FAILED, missing.state());
        H stale = new H(); WindowSessionRecord rec = stale.openTracked(); stale.bridge.lag = 4; stale.clock[0] = 110;
        ClickReceipt denied = stale.executor.click(rec, pickup(rec, "stale")); assertEquals(ClickStatus.NOT_SENT, denied.status()); assertEquals("RTS-INT-007", denied.diagnosticCode()); assertEquals(0, stale.bridge.sentOps);
        H noAuto = new H(); WindowSessionRecord r = noAuto.openTracked(); noAuto.control.auto = false; ClickReceipt paused = noAuto.executor.click(r, pickup(r, "paused")); assertEquals(ClickStatus.NOT_SENT, paused.status()); assertEquals(0, noAuto.bridge.sentOps); assertEquals(SessionState.YIELDED, r.state());
    }
}
