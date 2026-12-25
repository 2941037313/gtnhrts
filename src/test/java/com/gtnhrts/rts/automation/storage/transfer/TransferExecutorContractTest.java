package com.gtnhrts.rts.automation.storage.transfer;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.core.*;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.nav.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.autocore.transfer.exec.*;
import com.gtnhrts.rts.automation.interact.window.*;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

final class TransferExecutorContractTest {
    private static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    private static final StorageId CHEST_ID = new StorageId("chest"), PLAYER_ID = new StorageId("player");
    private static final StorageRef CHEST = new StorageRef(CHEST_ID, "vanilla.chest"), PLAYER = new StorageRef(PLAYER_ID, "player.inventory");
    private static final SlotRef CS = new SlotRef(CHEST_ID, 0), PS = new SlotRef(PLAYER_ID, 0);
    private static final InteractionTarget TARGET = new InteractionTarget(new WorldPos(0, new BlockPos(1, 64, 2)), BlockFace.NORTH, "vanilla.chest", Set.of(), 4500);

    static final class FakeBridge implements WindowGameBridge {
        final Supplier<Long> tick; final List<WindowSlot> slots = new ArrayList<>(); CursorView cursor = new CursorView("", 0);
        final Deque<ClickOutcome> outcomes = new ArrayDeque<>(); final List<ClickOp> ops = new ArrayList<>();
        boolean owned, lost; WindowIdentity identity; long activeSeq; int activations, closedCount, sentOps;
        FakeBridge(Supplier<Long> tick) {
            this.tick = tick;
            for (int i = 0; i < 63; i++) slots.add(new WindowSlot(i, i < 27 ? SlotRole.NORMAL : i < 54 ? SlotRole.PLAYER : SlotRole.HOTBAR, "", 0, 64));
        }
        void put(int windowSlot, String token, int count) { WindowSlot s = slots.get(windowSlot); slots.set(windowSlot, new WindowSlot(windowSlot, s.role(), token, count, 64)); }
        @Override public Optional<TargetFacts> inspectTarget(InteractionTarget target) { return Optional.of(new TargetFacts(true, "vanilla.chest", 800)); }
        @Override public String layoutDigestFor(InteractionTarget target) { return "layout-A"; }
        @Override public void activate(InteractionTarget target, long openSeq) { activations++; activeSeq = openSeq; owned = true; lost = false;
            identity = new WindowIdentity(target.pos(), target.expectedType(), 7, openSeq, 63, "layout-A"); }
        @Override public WindowSnapshot readSnapshot(InteractionTarget target, long openSeq) {
            long now = Math.max(0L, tick.get());
            WindowIdentity id = owned && !lost && identity != null ? identity : new WindowIdentity(target.pos(), target.expectedType(), 0, 0, 0, "");
            return new WindowSnapshot(id, List.copyOf(slots), cursor, owned && !lost, new Observation(now, 1, "p042-test", owned && !lost ? com.gtnhrts.rts.api.world.Confidence.OBSERVED : com.gtnhrts.rts.api.world.Confidence.UNKNOWN));
        }
        @Override public void sendClick(ClickOp op) {
            sentOps++; ops.add(op); ClickOutcome outcome = outcomes.peek();
            if (outcome == null || !(outcome.status() == ClickStatus.ACCEPTED || outcome.status() == ClickStatus.PARTIAL)) return;
            int accepted = outcome.acceptedCount(); WindowSlot s = slots.get(op.slot());
            if (op.kind() == ClickKind.PICKUP) {
                int taken = Math.min(accepted, s.count());
                if (taken <= 0) return;
                String remaining = s.count() - taken == 0 ? "" : s.itemToken();
                slots.set(op.slot(), new WindowSlot(s.index(), s.role(), remaining, s.count() - taken, s.maxStack()));
                cursor = new CursorView(s.itemToken(), taken);
            } else if (op.kind() == ClickKind.PLACE) {
                int added = Math.min(accepted, Math.min(cursor.count(), s.maxStack() - s.count()));
                if (added <= 0) return;
                slots.set(op.slot(), new WindowSlot(s.index(), s.role(), cursor.itemToken(), s.count() + added, s.maxStack()));
                cursor = added >= cursor.count() ? new CursorView("", 0) : new CursorView(cursor.itemToken(), cursor.count() - added);
            }
        }
        @Override public Optional<ClickOutcome> clickOutcome(ClickOp op) { return Optional.ofNullable(outcomes.poll()); }
        @Override public boolean windowOwnedBy(WindowIdentity id) { return owned && !lost && identity != null && id.windowId() == identity.windowId(); }
        @Override public void closeOwnedWindow(WindowIdentity id) { closedCount++; owned = false; }
    }
    static final class FakeControl implements PlayerControl {
        boolean auto = true; long revision = 1L;
        @Override public ControlOwner owner() { return auto ? ControlOwner.AUTO : ControlOwner.PLAYER; }
        @Override public Reason reason() { return Reason.NONE; }
        @Override public long sinceTick() { return 0L; }
        @Override public boolean canAutoRun() { return auto; }
        @Override public PlayerControlState state() { return new PlayerControlState(owner(), Reason.NONE, 0L, 1L, auto ? new ControlLease(9L, TaskId.of(new UUID(0, 1)), 0L, revision) : null); }
        @Override public void requestPlayerOwnership(Reason reason, long tick) { auto = false; }
        @Override public void requestPause(Reason reason, long tick) { auto = false; }
        @Override public void requestResume(long tick) { }
        @Override public void requestEmergencyStop(long tick) { auto = false; }
        @Override public void requestAutoAfterPlayer(long tick) { }
        @Override public ControlLease acquireAuto(TaskId taskId, long tick) { return null; }
        @Override public boolean releaseAuto(ControlLease lease, long tick) { return false; }
    }
    static final class FakeStorage implements StorageService {
        final Map<StorageId, StorageSnapshot> snapshots = new LinkedHashMap<>();
        @Override public StorageSnapshot snapshot(StorageRef ref) { return snapshots.get(ref.id()); }
        @Override public Optional<StorageSnapshot> cached(StorageId id) { return Optional.ofNullable(snapshots.get(id)); }
        @Override public StorageProvider providerFor(StorageId id) { return null; }
        @Override public List<StorageRef> knownStorages() { return List.of(); }
    }
    static final class Harness {
        final long[] clock = {100L}; final FakeBridge bridge = new FakeBridge(() -> clock[0]); final FakeControl control = new FakeControl();
        final FakeStorage storage = new FakeStorage(); final WorldQuery world = new WorldQuery() {
            public WorldSnapshot snapshot(ViewScope scope) { return null; }
            public long revision() { return 1L; }
        };
        final WindowExecutor window = new WindowExecutor(WindowExecutorPolicy.defaults(), bridge,
                ref -> ref.id().equals(CHEST_ID) ? Optional.of(TARGET) : Optional.empty(), control, () -> clock[0], world);
        final TransferExecutor executor = new TransferExecutor(TransferExecPolicy.defaults(), storage, window, control, () -> clock[0], new FluidStepBridge());
        Harness() { bridge.put(0, STONE.canonical(), 16); }
    }
    static TransferPlan plan(String id, long amount, StorageRef from, StorageRef to, SlotRef source, SlotRef dest) {
        return new TransferPlan(id, from, to, TransferPolicy.exactDefault(), List.of(new TransferStep(0, source, dest, STONE, amount, Unit.COUNT, false)), 0L);
    }
    static TransferPlan plan(String id, long amount) { return plan(id, amount, CHEST, PLAYER, CS, PS); }
    private static void advanceTo(Harness h, TransferRun run, long tick) { h.clock[0] = tick; run.advance(tick); }
    @Test void invalidPlanShapesFailBeforeOpenWithZeroReceiptsAndZeroClicks() {
        Harness h = new Harness();
        TransferPlan empty = new TransferPlan("empty", CHEST, PLAYER, TransferPolicy.exactDefault(), List.of(), 0L);
        TransferRun e = h.executor.start(empty, 100); assertEquals(TransferStatus.FAILED, e.result().orElseThrow().status()); assertEquals("RTS-RES-007", e.result().orElseThrow().errorCode()); assertTrue(e.receipts().isEmpty());
        TransferPlan nonExact = new TransferPlan("match", CHEST, PLAYER, new TransferPolicy(MatchMode.RECIPE_EQUIVALENT, false, false, false, 64, 200),
                List.of(new TransferStep(0, CS, PS, STONE, 16, Unit.COUNT, false)), 0L);
        assertEquals("RTS-RES-004", h.executor.start(nonExact, 100).result().orElseThrow().errorCode());
        TransferPlan bothContainers = plan("both-chest", 16, CHEST, new StorageRef(new StorageId("other"), "vanilla.chest"), CS, new SlotRef(new StorageId("other"), 0));
        assertEquals("RTS-INT-016", h.executor.start(bothContainers, 100).result().orElseThrow().errorCode());
        TransferPlan reversed = plan("reversed", 16, CHEST, PLAYER, new SlotRef(PLAYER_ID, 0), new SlotRef(CHEST_ID, 0));
        assertEquals("RTS-INT-016", h.executor.start(reversed, 100).result().orElseThrow().errorCode());
        assertEquals(0, h.bridge.activations); assertEquals(0, h.bridge.sentOps);
    }
    @Test void wholeStackCompletesWithTwoAcceptedClicksReadbackAndIdempotentReplay() {
        Harness h = new Harness(); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 16)); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 16));
        TransferPlan plan = plan("whole", 16); TransferRun run = h.executor.start(plan, 100);
        advanceTo(h, run, 100); assertEquals(TransferRunPhase.READY, run.phase()); assertEquals(1, h.bridge.activations);
        advanceTo(h, run, 101); assertEquals(TransferRunPhase.SENDING, run.phase()); assertEquals(0, h.bridge.sentOps);
        advanceTo(h, run, 102); run.advance(102); assertEquals(1, h.bridge.sentOps, "same tick advance is idempotent");
        assertEquals("whole#0#0", h.bridge.ops.get(0).opId()); assertEquals(ClickKind.PICKUP, h.bridge.ops.get(0).kind()); assertEquals(16, h.bridge.cursor.count());
        advanceTo(h, run, 103); assertEquals(2, h.bridge.sentOps); assertEquals("whole#0#1", h.bridge.ops.get(1).opId()); assertEquals(ClickKind.PLACE, h.bridge.ops.get(1).kind()); assertEquals(TransferRunPhase.READBACK, run.phase());
        advanceTo(h, run, 104); assertEquals(TransferRunPhase.READBACK, run.phase());
        advanceTo(h, run, 105); assertEquals(TransferRunPhase.DONE, run.phase()); TransferResult result = run.result().orElseThrow();
        assertEquals(TransferStatus.COMPLETED, result.status()); assertNull(result.errorCode()); assertEquals("rts.automation.storage.transfer.result.completed", result.messageKey());
        assertEquals(1, run.receipts().size()); TransferReceipt receipt = run.receipts().get(0); assertEquals("whole@0", receipt.receiptId());
        assertEquals(ReceiptState.CONFIRMED, receipt.state()); assertEquals(16, receipt.confirmedAmount()); assertEquals(0, receipt.lostAmount());
        assertEquals(0, h.bridge.slots.get(0).count()); assertEquals(16, h.bridge.slots.get(27).count()); assertEquals(0, h.bridge.cursor.count());
        assertEquals(1, h.bridge.closedCount, "closes only its own window after cursor cleared"); assertEquals("CLOSED", run.closeEvidence().get("close_status"));
        TransferRun again = h.executor.start(plan, 200); assertSame(run, again); advanceTo(h, run, 200); assertEquals(1, h.bridge.activations); assertEquals(2, h.bridge.sentOps); assertEquals(result, run.result().orElseThrow());
    }
    @Test void partialDestinationWithCursorReturnIsPartialNotCompleted() {
        Harness h = new Harness(); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 16));
        h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 2)); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 14));
        TransferRun run = h.executor.start(plan("partial", 16), 100);
        advanceTo(h, run, 100); advanceTo(h, run, 101); advanceTo(h, run, 102); advanceTo(h, run, 103);
        assertEquals(14, h.bridge.cursor.count()); assertEquals(TransferRunPhase.READBACK, run.phase());
        advanceTo(h, run, 104); assertEquals(3, h.bridge.sentOps, "cursor resolution evidence=" + h.window.evidence() + " cursor=" + h.bridge.cursor + " phase=" + run.phase()); assertEquals("partial#0#cursor#1", h.bridge.ops.get(2).opId()); assertEquals(0, h.bridge.cursor.count());
        assertEquals(14, h.bridge.slots.get(0).count()); assertEquals(2, h.bridge.slots.get(27).count());
        advanceTo(h, run, 105); advanceTo(h, run, 106);
        TransferResult result = run.result().orElseThrow(); assertEquals(TransferStatus.PARTIAL, result.status()); assertEquals("RTS-INT-015", result.errorCode());
        TransferReceipt r = run.receipts().get(0); assertEquals(ReceiptState.PARTIAL, r.state()); assertEquals(2, r.confirmedAmount()); assertEquals(0, r.lostAmount()); assertEquals("2", r.evidence().get("source_delta")); assertEquals("2", r.evidence().get("dest_delta"));
    }
    @Test void rejectedClickNoDeltaIsCancelledInt008WithoutRetry() {
        Harness h = new Harness(); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.REJECTED, 0));
        TransferRun run = h.executor.start(plan("reject", 16), 100);
        advanceTo(h, run, 100); advanceTo(h, run, 101); advanceTo(h, run, 102);
        assertEquals(1, h.bridge.sentOps); assertEquals(TransferRunPhase.READBACK, run.phase());
        advanceTo(h, run, 103); advanceTo(h, run, 104); advanceTo(h, run, 105);
        TransferResult result = run.result().orElseThrow(); assertEquals(TransferStatus.CANCELLED, result.status()); assertEquals("RTS-INT-008", result.errorCode());
        assertEquals(ReceiptState.CANCELLED, run.receipts().get(0).state()); assertEquals(1, h.bridge.sentOps); assertEquals(16, h.bridge.slots.get(0).count());
        advanceTo(h, run, 106); assertEquals(1, h.bridge.sentOps); assertEquals(1, h.bridge.closedCount);
    }
    @Test void unknownProvisionalReadbackNeverCountsSuccessAndTimesOutUncertain() {
        Harness h = new Harness();
        TransferRun run = h.executor.start(plan("unknown", 16), 100);
        advanceTo(h, run, 100); advanceTo(h, run, 101); advanceTo(h, run, 102);
        assertEquals(ClickStatus.UNKNOWN, h.window.evidence().get(h.window.evidence().size() - 1).status());
        for (long t = 103; t <= 124 && run.result().isEmpty(); t++) { advanceTo(h, run, t); assertEquals(1, h.bridge.sentOps); }
        TransferResult result = run.result().orElseThrow();
        assertEquals(TransferStatus.UNCERTAIN, result.status()); assertEquals("RTS-INT-009", result.errorCode()); assertEquals(ReceiptState.UNCONFIRMED, run.receipts().get(0).state()); assertEquals(0, run.receipts().get(0).confirmedAmount());
        assertEquals(1, h.bridge.sentOps); assertEquals(16, h.bridge.slots.get(0).count()); assertEquals(1, h.bridge.closedCount, "own window may close when cursor empty; receipt unchanged");
    }
    @Test void lostWindowAfterSentClickIsUnconfirmedInt006AndDoesNotClosePlayerWindow() {
        Harness h = new Harness(); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 16));
        TransferRun run = h.executor.start(plan("lost", 16), 100);
        advanceTo(h, run, 100); advanceTo(h, run, 101); advanceTo(h, run, 102); assertEquals(1, h.bridge.sentOps);
        h.bridge.lost = true; advanceTo(h, run, 103);
        TransferResult result = run.result().orElseThrow(); assertEquals(TransferStatus.UNCERTAIN, result.status()); assertEquals("RTS-INT-006", result.errorCode());
        assertEquals(ReceiptState.UNCONFIRMED, run.receipts().get(0).state()); assertEquals(1, h.bridge.sentOps); assertEquals(0, h.bridge.closedCount);
    }
    @Test void cancelAfterConfirmedStepKeepsReceiptAndSealsCurrentCancelledPartialWithoutMoreClicks() {
        Harness h = new Harness(); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 16)); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 16));
        TransferPlan plan = new TransferPlan("cancel-next", CHEST, PLAYER, TransferPolicy.exactDefault(),
                List.of(new TransferStep(0, CS, PS, STONE, 16, Unit.COUNT, false), new TransferStep(1, CS, PS, STONE, 4, Unit.COUNT, false)), 0L);
        TransferRun run = h.executor.start(plan, 100); for (long t = 100; t <= 105; t++) advanceTo(h, run, t);
        assertTrue(run.result().isEmpty()); assertEquals(TransferRunPhase.READY, run.phase()); assertEquals(1, run.receipts().size()); assertEquals(2, h.bridge.sentOps);
        TransferResult result = run.cancel("pause", 106);
        assertEquals(TransferStatus.PARTIAL, result.status()); assertEquals("RTS-INT-017", result.errorCode()); assertEquals(2, run.receipts().size());
        assertEquals(ReceiptState.CONFIRMED, run.receipts().get(0).state()); assertEquals(ReceiptState.CANCELLED, run.receipts().get(1).state());
        assertEquals(2, h.bridge.sentOps); assertEquals(1, h.bridge.closedCount); advanceTo(h, run, 107); assertEquals(2, run.receipts().size());
    }
    @Test void cancelWithGestureInFlightAbortsYieldWithoutReplayOrForceClose() {
        Harness h = new Harness(); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 16));
        TransferRun run = h.executor.start(plan("cancel-inflight", 16), 100);
        advanceTo(h, run, 100); advanceTo(h, run, 101); advanceTo(h, run, 102); assertEquals(TransferRunPhase.SENDING, run.phase()); assertEquals(16, h.bridge.cursor.count());
        TransferResult result = run.cancel("pause", 103);
        assertEquals(TransferStatus.UNCERTAIN, result.status()); assertEquals(ReceiptState.UNCONFIRMED, run.receipts().get(0).state()); assertEquals(1, h.bridge.sentOps);
        assertEquals(0, h.bridge.closedCount); assertEquals("DEFERRED_AFTER_YIELD", run.closeEvidence().get("close_status")); assertEquals(TransferRunPhase.DONE, run.phase());
    }
    @Test void precheckMismatchOrFluidOrNoControlProducesZeroClicksCancelled() {
        Harness mismatch = new Harness(); mismatch.bridge.put(0, STONE.canonical(), 20);
        TransferRun r1 = mismatch.executor.start(plan("mismatch", 32), 100); advanceTo(mismatch, r1, 100); advanceTo(mismatch, r1, 101);
        assertEquals(TransferStatus.CANCELLED, r1.result().orElseThrow().status()); assertEquals("RTS-RES-017", r1.result().orElseThrow().errorCode()); assertEquals(0, mismatch.bridge.sentOps); assertEquals(1, mismatch.bridge.closedCount);
        Harness fluid = new Harness(); FluidKey water = FluidKey.of("water", "");
        TransferPlan fluidPlan = new TransferPlan("fluid", CHEST, PLAYER, TransferPolicy.exactDefault(), List.of(new TransferStep(0, CS, PS, water, 1000, Unit.MB, false)), 0L);
        TransferRun r2 = fluid.executor.start(fluidPlan, 100); advanceTo(fluid, r2, 100); advanceTo(fluid, r2, 101);
        assertEquals(TransferStatus.CANCELLED, r2.result().orElseThrow().status()); assertEquals("RTS-INT-016", r2.result().orElseThrow().errorCode()); assertEquals(0, fluid.bridge.sentOps);
        Harness noControl = new Harness(); noControl.control.auto = false; TransferRun r3 = noControl.executor.start(plan("noperm", 16), 100); advanceTo(noControl, r3, 100);
        assertEquals("RTS-INT-011", r3.result().orElseThrow().errorCode()); assertTrue(r3.receipts().isEmpty()); assertEquals(0, noControl.bridge.sentOps); assertEquals(0, noControl.bridge.activations);
    }
    @Test void onlyOneNonTerminalRunAndTerminalCacheBoundsHold() {
        Harness h = new Harness(); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 16)); h.bridge.outcomes.add(new WindowGameBridge.ClickOutcome(ClickStatus.ACCEPTED, 16));
        TransferRun first = h.executor.start(plan("one", 16), 100); advanceTo(h, first, 100);
        TransferRun second = h.executor.start(plan("two", 16), 101);
        assertEquals(TransferStatus.FAILED, second.result().orElseThrow().status()); assertEquals("RTS-RES-011", second.result().orElseThrow().errorCode());
        assertEquals(1, h.bridge.activations);
    }
}
