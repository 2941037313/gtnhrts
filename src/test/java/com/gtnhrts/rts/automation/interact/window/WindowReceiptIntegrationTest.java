package com.gtnhrts.rts.automation.interact.window;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.interact.ClickKind;
import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickReceipt;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.CloseReceipt;
import com.gtnhrts.rts.api.interact.CloseStatus;
import com.gtnhrts.rts.api.interact.CursorView;
import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.interact.SessionState;
import com.gtnhrts.rts.api.interact.SlotRole;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import com.gtnhrts.rts.api.interact.WindowSlot;
import com.gtnhrts.rts.api.interact.WindowSnapshot;
import com.gtnhrts.rts.api.nav.ControlLease;
import com.gtnhrts.rts.api.nav.ControlOwner;
import com.gtnhrts.rts.api.nav.PlayerControl;
import com.gtnhrts.rts.api.nav.PlayerControlState;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.api.world.WorldSnapshot;
import com.gtnhrts.rts.autocore.window.ClickReceiptObserver;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaKind;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaSlotLayouts;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * W1a end-to-end headless receipt wiring: real {@link WindowExecutor} + real
 * {@link ClickReceiptObserver} + real {@link WindowReceiptHook} (dispatch/installed observer) with a
 * fake MC bridge that plays C0E/S32/S30/S2F exactly like the mixin observation points.
 *
 * <p>Every interaction used by the executor goes through the public {@code InteractionPort} API; the
 * fake bridge applies the client prediction inside {@code sendClick} (as PlayerControllerMP does),
 * so tests can prove that prediction alone is never reported as a confirmation.
 */
final class WindowReceiptIntegrationTest {
    private static final int CHEST_SLOTS = 63;
    private static final long START = 100L;
    private static final long CLICK_TIMEOUT = WindowExecutorPolicy.defaults().clickTimeoutTicks();

    @AfterEach
    void clearHook() {
        WindowReceiptHook.endDispatch();
        ClickReceiptObserver installed = WindowReceiptHook.installed();
        if (installed != null) WindowReceiptHook.uninstall(installed);
    }

    // ---- fake MC bridge with real observer/hook wiring ----

    private static final class ReceiptBridge implements WindowGameBridge {
        final Supplier<Long> tick;
        final ClickReceiptObserver observer = new ClickReceiptObserver(CLICK_TIMEOUT);
        final VanillaKind kind;
        final List<WindowSlot> slots = new ArrayList<>();
        final String digest;
        Object currentConnection = new Object();
        CursorView cursor = new CursorView("", 0);
        int windowId = 7;
        long activeSeq; long activeWindowId;
        InteractionTarget target;
        boolean loaded = true;
        boolean confirmOnOpen = true;
        boolean owned;
        boolean lost;
        int sentOps, activations, closedCount, actionSeq;
        int lastAction; int lastSlot;
        private List<WindowSlot> baselineSlots;
        private CursorView baselineCursor;

        ReceiptBridge(Supplier<Long> tick, VanillaKind kind) {
            this.tick = tick;
            this.kind = kind;
            this.digest = VanillaSlotLayouts.expectedLayoutDigest(kind);
            rebuild(kind);
        }

        void rebuild(VanillaKind value) {
            slots.clear();
            for (WindowSlot spec : defaultSlots(value)) slots.add(spec);
            cursor = new CursorView("", 0);
        }

        static List<WindowSlot> defaultSlots(VanillaKind kind) {
            List<WindowSlot> result = new ArrayList<>();
            if (kind == VanillaKind.CRAFTING_TABLE) {
                result.add(new WindowSlot(0, SlotRole.OUTPUT, "", 0, 64));
                for (int i = 1; i <= 9; i++) result.add(new WindowSlot(i, SlotRole.CRAFT_IN, "", 0, 64));
                for (int i = 10; i <= 36; i++) result.add(new WindowSlot(i, SlotRole.PLAYER, "", 0, 64));
                for (int i = 37; i <= 45; i++) result.add(new WindowSlot(i, SlotRole.HOTBAR, "", 0, 64));
            } else {
                for (int i = 0; i < 27; i++) result.add(new WindowSlot(i, SlotRole.NORMAL, "", 0, 64));
                for (int i = 27; i < 54; i++) result.add(new WindowSlot(i, SlotRole.PLAYER, "", 0, 64));
                for (int i = 54; i < 63; i++) result.add(new WindowSlot(i, SlotRole.HOTBAR, "", 0, 64));
            }
            return result;
        }

        void installHook() {
            WindowReceiptHook.install(observer);
        }

        ReceiptBridge set(int index, String token, int count) {
            WindowSlot old = slots.get(index);
            slots.set(index, new WindowSlot(index, old.role(), count == 0 ? "" : token, count, old.maxStack()));
            return this;
        }

        ReceiptBridge setCursor(String token, int count) {
            cursor = new CursorView(count == 0 ? "" : token, count);
            return this;
        }

        ClickReceiptObserver.Readback readback() {
            return new ClickReceiptObserver.Readback(windowId, slots, cursor);
        }

        private ClickReceiptObserver.Readback liveReadback() {
            if (!owned || lost) return null;
            return readback();
        }

        @Override public Optional<TargetFacts> inspectTarget(InteractionTarget ignored) {
            return Optional.of(new TargetFacts(loaded, kind.containerType(), 800));
        }

        @Override public String layoutDigestFor(InteractionTarget ignored) {
            return digest;
        }

        @Override public void activate(InteractionTarget t, long openSeq) {
            activations++;
            target = t;
            activeSeq = openSeq;
            if (confirmOnOpen) {
                owned = true;
                lost = false;
                activeWindowId = windowId;
            }
        }

        @Override public WindowSnapshot readSnapshot(InteractionTarget t, long openSeq) {
            if (target == null) target = t;
            long now = tick.get();
            boolean visible = owned && !lost;
            WindowIdentity id = visible
                    ? new WindowIdentity(t.pos(), t.expectedType(), (int) activeWindowId, activeSeq, slots.size(), digest)
                    : new WindowIdentity(t.pos(), t.expectedType(), 0, 0, 0, "");
            return new WindowSnapshot(id, List.copyOf(slots), cursor, visible,
                    new Observation(Math.max(0L, now), 1L, "fake-receipt-bridge",
                            visible ? Confidence.OBSERVED : Confidence.UNKNOWN));
        }

        @Override public void sendClick(ClickOp op) {
            if (!owned || lost) throw new IllegalStateException("RTS-INT-006");
            if (slots.size() != op.expectedWindow().slotCount()) throw new IllegalStateException("RTS-INT-005");
            baselineSlots = List.copyOf(slots);
            baselineCursor = cursor;
            if (!observer.arm(currentConnection, op, readback(), tick.get())) throw new IllegalStateException("RTS-INT-007");
            sentOps++;
            lastSlot = op.slot();
            lastAction = ++actionSeq;
            applyPrediction(op);
            int mode = switch (op.kind()) {
                case PICKUP, PLACE -> 0;
                case QUICK_MOVE -> 1;
                case SWAP_HOTBAR -> 2;
                case PICKUP_ALL -> 6;
                case DROP -> 4;
            };
            WindowReceiptHook.beginDispatch(observer);
            try {
                WindowReceiptHook.onClickSent(currentConnection, windowId, op.slot(), op.button(), mode, lastAction);
            } finally {
                WindowReceiptHook.endDispatch();
            }
        }

        /** Mirrors the immediate client-side Container.slotClick prediction applied by windowClick. */
        private void applyPrediction(ClickOp op) {
            WindowSlot slot = slots.get(op.slot());
            if (op.kind() == ClickKind.PICKUP) {
                if (cursor.count() == 0) {
                    int take = op.button() == 0 ? slot.count() : (slot.count() + 1) / 2;
                    slots.set(op.slot(), new WindowSlot(slot.index(), slot.role(),
                            take >= slot.count() ? "" : slot.itemToken(), slot.count() - take, slot.maxStack()));
                    cursor = new CursorView(take >= slot.count() ? slot.itemToken() : slot.itemToken(), take);
                } else if (cursor.itemToken().equals(slot.itemToken())) {
                    int wanted = op.button() == 0 ? cursor.count() : 1;
                    int move = Math.min(wanted, slot.maxStack() - slot.count());
                    slots.set(op.slot(), new WindowSlot(slot.index(), slot.role(), slot.itemToken(), slot.count() + move, slot.maxStack()));
                    cursor = new CursorView(cursor.itemToken(), cursor.count() - move);
                }
            } else if (op.kind() == ClickKind.PLACE) {
                int wanted = op.button() == 0 ? cursor.count() : 1;
                int move = Math.min(wanted, slot.maxStack() - slot.count());
                slots.set(op.slot(), new WindowSlot(slot.index(), slot.role(), cursor.itemToken(), slot.count() + move, slot.maxStack()));
                cursor = new CursorView(cursor.itemToken(), cursor.count() - move);
            } else if (op.kind() == ClickKind.SWAP_HOTBAR) {
                int hotbar = slots.size() - 9 + op.button();
                WindowSlot hb = slots.get(hotbar);
                slots.set(op.slot(), new WindowSlot(slot.index(), slot.role(), hb.itemToken(), hb.count(), slot.maxStack()));
                slots.set(hotbar, new WindowSlot(hotbar, hb.role(), slot.itemToken(), slot.count(), hb.maxStack()));
            }
        }

        /** Server S32(true); the readback is whatever the client state currently is. */
        void accept(int action) {
            WindowReceiptHook.onConfirmed(currentConnection, windowId, action, true);
        }

        /** Server S32(false) followed by S30(all) and S2F(-1, -1, cursor), matching NetHandlerPlayServer. */
        void reject(int action) {
            slots.clear();
            slots.addAll(baselineSlots);
            cursor = baselineCursor;
            WindowReceiptHook.onConfirmed(currentConnection, windowId, action, false);
            WindowReceiptHook.onWindowItems(currentConnection, windowId, slots.size());
            WindowReceiptHook.onSetSlot(currentConnection, -1, -1, cursor.count());
        }

        /** Sends only the S32(false) ack without the resync packets. */
        void rejectAckOnly(int action) {
            WindowReceiptHook.onConfirmed(currentConnection, windowId, action, false);
        }

        void sendWindowItems(int otherWindowId) {
            WindowReceiptHook.onWindowItems(currentConnection, otherWindowId, slots.size());
        }

        /** A player/NEI click: outside bridge dispatch, so the hook must ignore its C0E. */
        int manualClick(int slot, int button, int mode) {
            int action = ++actionSeq;
            WindowReceiptHook.onClickSent(currentConnection, windowId, slot, button, mode, action);
            return action;
        }

        void acceptForeign(int action) {
            WindowReceiptHook.onConfirmed(currentConnection, windowId, action, true);
        }

        @Override public Optional<ClickOutcome> clickOutcome(ClickOp ignored) {
            ClickReceiptObserver.Verdict verdict = observer.evaluate(currentConnection, ignored, liveReadback(), tick.get());
            if (verdict == null) return Optional.empty();
            return Optional.of(new ClickOutcome(verdict.status(), verdict.acceptedCount()));
        }

        @Override public boolean windowOwnedBy(WindowIdentity identity) {
            return owned && !lost && identity != null && identity.windowId() == activeWindowId;
        }

        @Override public void closeOwnedWindow(WindowIdentity identity) {
            closedCount++;
            owned = false;
            lost = true;
        }
    }

    private static final class FixedControl implements PlayerControl {
        boolean auto = true;
        long revision = 1;

        @Override public ControlOwner owner() { return auto ? ControlOwner.AUTO : ControlOwner.PLAYER; }
        @Override public Reason reason() { return Reason.NONE; }
        @Override public long sinceTick() { return 0; }
        @Override public boolean canAutoRun() { return auto; }
        @Override public PlayerControlState state() {
            return new PlayerControlState(owner(), Reason.NONE, 0, 1,
                    auto ? new ControlLease(9, TaskId.of(new UUID(0, 1)), 0, revision) : null);
        }
        @Override public void requestPlayerOwnership(Reason reason, long tick) { auto = false; }
        @Override public void requestPause(Reason reason, long tick) { auto = false; }
        @Override public void requestResume(long tick) { }
        @Override public void requestEmergencyStop(long tick) { auto = false; }
        @Override public void requestAutoAfterPlayer(long tick) { }
        @Override public ControlLease acquireAuto(TaskId taskId, long tick) { return null; }
        @Override public boolean releaseAuto(ControlLease lease, long tick) { return false; }
    }

    private static final class H {
        final long[] clock = {START};
        final ReceiptBridge bridge;
        final FixedControl control = new FixedControl();
        final InteractionTarget target;
        final WindowExecutor executor;

        H() { this(VanillaKind.CHEST); }

        H(VanillaKind kind) {
            bridge = new ReceiptBridge(() -> clock[0], kind);
            bridge.installHook();
            target = new InteractionTarget(new WorldPos(0, new BlockPos(10, 64, 20)), BlockFace.NORTH, kind.containerType(), Set.of(), 4500);
            executor = new WindowExecutor(WindowExecutorPolicy.defaults(), bridge, ref -> Optional.of(target), control,
                    () -> clock[0], new WorldQuery() {
                        public WorldSnapshot snapshot(ViewScope scope) { return null; }
                        public long revision() { return 1L; }
                    });
        }

        WindowSessionRecord open() {
            WindowSessionRecord rec = (WindowSessionRecord) executor.open(target, OpenPolicy.standard());
            assertEquals(SessionState.CONFIRMED, rec.state());
            return rec;
        }

        ClickOp pickup(WindowSessionRecord rec, String opId, int slot, String token, int count) {
            return new ClickOp(opId, rec.identity(), slot, ClickKind.PICKUP, 0, token, count);
        }
    }

    // ---- tests ----

    @Test
    void acceptedReceiptNeedsServerAckAndReadbackAndNeverResends() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        assertTrue(h.executor.activeSession().isEmpty());
        assertFalse(h.executor.automationOwnsOrOpeningWindow());
        WindowSessionRecord rec = h.open();
        assertSame(rec, h.executor.activeSession().orElseThrow());
        assertTrue(h.executor.automationOwnsOrOpeningWindow());
        assertTrue(h.executor.receipt(rec, "missing").isEmpty());

        ClickOp op = h.pickup(rec, "pick-1", 0, "minecraft:stone", 16);
        ClickReceipt provisional = h.executor.click(rec, op);
        assertEquals(ClickStatus.UNKNOWN, provisional.status());
        assertEquals("RTS-INT-009", provisional.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);
        assertEquals(WindowExecutor.ReceiptPhase.PROVISIONAL, h.executor.receiptPhase(rec, "pick-1"));
        assertEquals(provisional, h.executor.receipt(rec, "pick-1").orElseThrow());
        // Prediction is already applied in the bridge state, but without S32 it can never confirm.
        assertEquals("", h.bridge.slots.get(0).itemToken());
        assertEquals(16, h.bridge.cursor.count());

        h.clock[0] = START + 1;
        h.executor.poll(h.clock[0]);
        assertTrue(rec.provisionalOpIds().contains("pick-1"));
        assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("pick-1").status());
        assertEquals(1, h.bridge.sentOps, "polling must never resend the click");

        h.bridge.accept(h.bridge.lastAction);
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        ClickReceipt accepted = rec.receiptByOpId().get("pick-1");
        assertEquals(ClickStatus.ACCEPTED, accepted.status());
        assertEquals(16, accepted.acceptedCount());
        assertNull(accepted.diagnosticCode());
        assertEquals(WindowExecutor.ReceiptPhase.FINAL, h.executor.receiptPhase(rec, "pick-1"));
        assertEquals(accepted, h.executor.receipt(rec, "pick-1").orElseThrow());
        assertEquals(1, h.bridge.sentOps);

        // Replaying the same op id returns the stored receipt and sends no second C0E.
        ClickReceipt replay = h.executor.click(rec, op);
        assertEquals(ClickStatus.ACCEPTED, replay.status());
        assertEquals(16, replay.acceptedCount());
        assertEquals("RTS-INT-018", replay.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);

        // Readback was applied by the prediction before the ack; no S2F/S30 is required for acceptance.
        assertTrue(h.bridge.observer.sawSlotSync() == false);
    }

    @Test
    void predictionWithoutS32TimesOutAndLateAckCannotConfirm() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        ClickOp op = h.pickup(rec, "pred-only", 0, "minecraft:stone", 16);
        ClickReceipt provisional = h.executor.click(rec, op);
        assertEquals(ClickStatus.UNKNOWN, provisional.status());

        h.clock[0] = START + CLICK_TIMEOUT - 1;
        h.executor.poll(h.clock[0]);
        assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("pred-only").status());
        assertEquals(1, h.bridge.sentOps);

        h.clock[0] = START + CLICK_TIMEOUT;
        h.executor.poll(h.clock[0]);
        ClickReceipt timedOut = rec.receiptByOpId().get("pred-only");
        assertEquals(ClickStatus.TIMEOUT, timedOut.status());
        assertEquals("RTS-INT-009", timedOut.diagnosticCode());
        assertEquals(WindowExecutor.ReceiptPhase.FINAL, h.executor.receiptPhase(rec, "pred-only"));
        assertTrue(rec.provisionalOpIds().isEmpty());
        assertEquals(1, h.bridge.sentOps);

        // A late server ack after the executor timed out cannot rewrite the stored receipt.
        h.bridge.accept(h.bridge.lastAction);
        h.clock[0] = START + CLICK_TIMEOUT + 1;
        h.executor.poll(h.clock[0]);
        assertEquals(ClickStatus.TIMEOUT, rec.receiptByOpId().get("pred-only").status());
        ClickReceipt replay = h.executor.click(rec, op);
        assertEquals(ClickStatus.TIMEOUT, replay.status());
        assertEquals("RTS-INT-018", replay.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);
    }

    @Test
    void rejectedReceiptRequiresFullResyncSequenceAndNeverResends() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        ClickOp op = h.pickup(rec, "rej-1", 0, "minecraft:stone", 16);
        h.executor.click(rec, op);
        int action = h.bridge.lastAction;

        h.bridge.rejectAckOnly(action);
        h.clock[0] = START + 1;
        h.executor.poll(h.clock[0]);
        assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("rej-1").status(), "S32(false) alone is not a rejection");
        assertTrue(rec.provisionalOpIds().contains("rej-1"));

        h.bridge.sendWindowItems(h.bridge.windowId);
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("rej-1").status(), "S30 alone is not a rejection");

        WindowReceiptHook.onSetSlot(h.bridge.currentConnection, -1, -1, h.bridge.cursor.count());
        h.clock[0] = START + 3;
        h.executor.poll(h.clock[0]);
        ClickReceipt rejected = rec.receiptByOpId().get("rej-1");
        assertEquals(ClickStatus.REJECTED, rejected.status());
        assertEquals(0, rejected.acceptedCount());
        assertEquals("RTS-INT-008", rejected.diagnosticCode());
        assertTrue(rec.resyncRequired());
        assertEquals(1, h.bridge.sentOps);

        // The resync read clears the resync gate; replay still returns the stored REJECTED with no resend.
        h.clock[0] = START + 4;
        h.executor.read(rec);
        assertFalse(rec.resyncRequired());
        ClickReceipt replay = h.executor.click(rec, op);
        assertEquals(ClickStatus.REJECTED, replay.status());
        assertEquals("RTS-INT-018", replay.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);
    }

    @Test
    void incompleteRejectionTimesOutInsteadOfBecomingRejected() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        ClickOp op = h.pickup(rec, "rej-incomplete", 0, "minecraft:stone", 16);
        h.executor.click(rec, op);
        h.bridge.rejectAckOnly(h.bridge.lastAction);
        h.clock[0] = START + CLICK_TIMEOUT;
        h.executor.poll(h.clock[0]);
        ClickReceipt receipt = rec.receiptByOpId().get("rej-incomplete");
        assertEquals(ClickStatus.TIMEOUT, receipt.status());
        assertEquals("RTS-INT-009", receipt.diagnosticCode(), "a rejection without S30+S2F(-1,-1) is never REJECTED");
        assertEquals(1, h.bridge.sentOps);
    }

    @Test
    void partialReadbackYieldsPartialReceiptAndResyncGate() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        ClickOp op = h.pickup(rec, "partial-1", 0, "minecraft:stone", 16);
        h.executor.click(rec, op);
        // Simulate a server-accepted but partially moved state (5 of 16 reached the cursor).
        h.bridge.set(0, "minecraft:stone", 11);
        h.bridge.setCursor("minecraft:stone", 5);
        h.bridge.accept(h.bridge.lastAction);
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        ClickReceipt partial = rec.receiptByOpId().get("partial-1");
        assertEquals(ClickStatus.PARTIAL, partial.status());
        assertEquals(5, partial.acceptedCount());
        assertEquals("RTS-INT-015", partial.diagnosticCode());
        assertTrue(rec.resyncRequired());
        assertEquals(1, h.bridge.sentOps);

        // A new click is denied until the resync read; replay returns the stored PARTIAL without resend.
        ClickReceipt blocked = h.executor.click(rec, h.pickup(rec, "after-partial", 0, "minecraft:stone", 11));
        assertEquals(ClickStatus.NOT_SENT, blocked.status());
        assertEquals("RTS-INT-007", blocked.diagnosticCode());
        h.clock[0] = START + 3;
        h.executor.read(rec);
        ClickReceipt replay = h.executor.click(rec, op);
        assertEquals(ClickStatus.PARTIAL, replay.status());
        assertEquals("RTS-INT-018", replay.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);
    }

    @Test
    void windowLossSettlesInflightClickAsUnknown006AndNeverReplays() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        ClickOp op = h.pickup(rec, "lost-inflight", 0, "minecraft:stone", 16);
        assertEquals(ClickStatus.UNKNOWN, h.executor.click(rec, op).status());
        assertEquals(1, h.bridge.sentOps);

        h.bridge.lost = true;
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        assertEquals(SessionState.FAILED, rec.state());
        ClickReceipt settled = rec.receiptByOpId().get("lost-inflight");
        assertEquals(ClickStatus.UNKNOWN, settled.status());
        assertEquals("RTS-INT-006", settled.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);
        assertFalse(h.executor.automationOwnsOrOpeningWindow());
        assertTrue(h.executor.activeSession().isEmpty());

        // Replay uses the stored UNKNOWN; a new op is denied against the failed session.
        ClickReceipt replay = h.executor.click(rec, op);
        assertEquals(ClickStatus.UNKNOWN, replay.status());
        assertEquals("RTS-INT-018", replay.diagnosticCode());
        ClickReceipt fresh = h.executor.click(rec, h.pickup(rec, "after-loss", 0, "minecraft:stone", 16));
        assertEquals(ClickStatus.NOT_SENT, fresh.status());
        assertEquals("RTS-INT-006", fresh.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);
    }

    @Test
    void windowReplacementDuringPendingClickInvalidatesTheReceipt() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        ClickOp op = h.pickup(rec, "replaced", 0, "minecraft:stone", 16);
        h.executor.click(rec, op);
        int action = h.bridge.lastAction;
        // Another window replaces the open container; its S30(armored window id is different) arrives.
        h.bridge.sendWindowItems(h.bridge.windowId + 1);
        // The old action's late S32(true) must not be accepted after the switch.
        h.bridge.accept(action);
        // The container was actually replaced by window 8 (the snapshot can no longer match the session).
        h.bridge.windowId = 8;
        h.bridge.activeWindowId = 8;
        h.clock[0] = START + 3;
        h.executor.poll(h.clock[0]);
        ClickReceipt receipt = rec.receiptByOpId().get("replaced");
        assertNotNull(receipt);
        assertEquals(ClickStatus.UNKNOWN, receipt.status(), "window switch invalidates the pending accepted candidate");
        assertEquals("RTS-INT-006", receipt.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);
    }

    @Test
    void connectionSwitchInvalidatesAndLateAckOnNewConnectionCannotConfirm() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        ClickOp op = h.pickup(rec, "conn-switch", 0, "minecraft:stone", 16);
        h.executor.click(rec, op);
        // Connection switched: new NetHandlerPlayClient identity, new S32(true) for the old action
        // arrives on the new connection; the old action must be invalid and time out, not accept.
        h.bridge.currentConnection = new Object();
        h.bridge.accept(h.bridge.lastAction);
        h.clock[0] = START + 5;
        h.executor.poll(h.clock[0]);
        assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("conn-switch").status());
        assertTrue(rec.provisionalOpIds().contains("conn-switch"));
        h.clock[0] = START + CLICK_TIMEOUT;
        h.executor.poll(h.clock[0]);
        ClickReceipt timedOut = rec.receiptByOpId().get("conn-switch");
        assertEquals(ClickStatus.TIMEOUT, timedOut.status());
        assertEquals("RTS-INT-009", timedOut.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);
    }

    @Test
    void takeoverYieldsPendingClickAndLateAckCannotRewriteTheReceipt() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        ClickOp op = h.pickup(rec, "takeover", 0, "minecraft:stone", 16);
        h.bridge.set(1, "minecraft:stone", 4);
        assertEquals(ClickStatus.UNKNOWN, h.executor.click(rec, op).status());
        int action = h.bridge.lastAction;

        h.executor.abortPending(rec, "esc");
        assertEquals(SessionState.YIELDED, rec.state());
        assertFalse(h.executor.automationOwnsOrOpeningWindow());
        assertTrue(h.executor.activeSession().isEmpty());
        ClickReceipt yielded = rec.receiptByOpId().get("takeover");
        assertEquals(ClickStatus.UNKNOWN, yielded.status());
        assertEquals("RTS-INT-011", yielded.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);

        // A late server acceptance after the yield does not rewrite the executor receipt.
        h.bridge.accept(action);
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("takeover").status());
        assertEquals("RTS-INT-011", rec.receiptByOpId().get("takeover").diagnosticCode());
        ClickReceipt replay = h.executor.click(rec, op);
        assertEquals(ClickStatus.UNKNOWN, replay.status());
        assertEquals("RTS-INT-018", replay.diagnosticCode());
        ClickReceipt fresh = h.executor.click(rec, h.pickup(rec, "after-takeover", 0, "minecraft:stone", 16));
        assertEquals(ClickStatus.NOT_SENT, fresh.status());
        assertEquals("RTS-INT-011", fresh.diagnosticCode());
        assertEquals(1, h.bridge.sentOps);

        // Closing a yielded session is not allowed and does not close the player's window.
        CloseReceipt close = h.executor.close(rec, CloseReason.YIELD);
        assertEquals(CloseStatus.NOT_OWNED, close.status());
        assertEquals(0, h.bridge.closedCount);
    }

    @Test
    void manualClicksDoNotFeedOrConfirmAutomationReceipts() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        h.bridge.set(1, "minecraft:dirt", 8);
        WindowSessionRecord rec = h.open();

        // A manual click outside bridge dispatch is ignored by the hook even though it carries the
        // same window/slot/button/mode, and its S32 cannot confirm anything.
        assertFalse(WindowReceiptHook.dispatching());
        int manualAction = h.bridge.manualClick(0, 0, 0);
        assertFalse(WindowReceiptHook.dispatching());
        h.bridge.acceptForeign(manualAction);
        assertTrue(h.executor.evidence().isEmpty());

        // Our bridge click binds its own action number; a manual S32 for another action is ignored.
        ClickOp ours = h.pickup(rec, "ours", 0, "minecraft:stone", 16);
        ClickReceipt provisional = h.executor.click(rec, ours);
        assertEquals(ClickStatus.UNKNOWN, provisional.status());
        int ourAction = h.bridge.lastAction;
        assertTrue(ourAction != manualAction);
        // Another manual click arrives while our op is pending; neither its C0E nor its S32 may
        // replace or confirm our receipt.
        int manualDuring = h.bridge.manualClick(1, 0, 0);
        h.bridge.acceptForeign(manualDuring);
        h.bridge.acceptForeign(manualAction);
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("ours").status(), "manual action ack never binds to the bridge op");
        h.bridge.accept(ourAction);
        h.clock[0] = START + 3;
        h.executor.poll(h.clock[0]);
        ClickReceipt accepted = rec.receiptByOpId().get("ours");
        assertEquals(ClickStatus.ACCEPTED, accepted.status());
        assertEquals(16, accepted.acceptedCount());
        assertEquals(1, h.bridge.sentOps, "manual clicks never reach the bridge send counter");
    }

    @Test
    void aManualClickThatDisturbsTheStatePreventsFalseAcceptance() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        ClickOp op = h.pickup(rec, "disturbed", 0, "minecraft:stone", 16);
        assertEquals(ClickStatus.UNKNOWN, h.executor.click(rec, op).status());
        int action = h.bridge.lastAction;
        // Player manually moves the predicted cursor stack into another slot before the server ack:
        // the readback no longer matches the expected pickup effect.
        h.bridge.set(0, "", 0);
        h.bridge.set(1, "minecraft:stone", 16);
        h.bridge.setCursor("", 0);
        h.bridge.accept(action);
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("disturbed").status());
        h.clock[0] = START + CLICK_TIMEOUT;
        h.executor.poll(h.clock[0]);
        ClickReceipt timedOut = rec.receiptByOpId().get("disturbed");
        assertEquals(ClickStatus.TIMEOUT, timedOut.status(), "S32(true) with a disturbed readback never becomes ACCEPTED");
        assertEquals(1, h.bridge.sentOps);
    }

    @Test
    void placeAndClosePathStaysReceiptVerified() {
        H h = new H();
        WindowSessionRecord rec = h.open();
        // Place 10 stone from cursor onto an empty player slot.
        h.bridge.setCursor("minecraft:stone", 10);
        ClickOp place = new ClickOp("place-1", rec.identity(), 30, ClickKind.PLACE, 0, "", 0);
        // The bridge baseline validates the clicked slot; the cursor is additional baseline state.
        assertEquals(ClickStatus.UNKNOWN, h.executor.click(rec, place).status());
        h.bridge.accept(h.bridge.lastAction);
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        ClickReceipt placed = rec.receiptByOpId().get("place-1");
        assertEquals(ClickStatus.ACCEPTED, placed.status());
        assertEquals(10, placed.acceptedCount());
        assertTrue(h.bridge.slots.get(30).count() == 10);
        assertEquals(0, h.bridge.cursor.count());
        // Close is only allowed when owned and cursor empty; the session becomes CLOSED.
        CloseReceipt close = h.executor.close(rec, CloseReason.NORMAL);
        assertEquals(CloseStatus.CLOSED, close.status());
        assertEquals(1, h.bridge.closedCount);
        assertTrue(h.executor.activeSession().isEmpty());
        assertFalse(h.executor.automationOwnsOrOpeningWindow());
        assertEquals(placed, h.executor.receipt(rec, "place-1").orElseThrow(), "stored receipts stay readable after close");
    }

    @Test
    void bridgeFailClosedWithoutAnyClientSessionOrForeignOp() {
        H h = new H();
        h.bridge.set(0, "minecraft:stone", 16);
        WindowSessionRecord rec = h.open();
        // A click for a different window id is never armed and never sent.
        ClickOp wrongWindow = new ClickOp("wrong-window", new WindowIdentity(rec.identity().target(), rec.identity().containerType(),
                999, rec.identity().openSeq(), rec.identity().slotCount(), rec.identity().layoutDigest()),
                0, ClickKind.PICKUP, 0, "minecraft:stone", 16);
        ClickReceipt denied = h.executor.click(rec, wrongWindow);
        assertEquals(ClickStatus.NOT_SENT, denied.status());
        assertEquals(0, h.bridge.sentOps);
        // Calling clickOutcome for an op that was never armed returns empty, not a verdict.
        assertTrue(h.bridge.observer.evaluate(h.bridge.currentConnection, wrongWindow, h.bridge.readback(), h.clock[0]) == null);

        // A target that is not a positive etc. operation is rejected before any C0E.
        ClickOp good = h.pickup(rec, "good", 0, "minecraft:stone", 16);
        h.bridge.set(0, "minecraft:stone", 15);
        ClickReceipt stale = h.executor.click(rec, good);
        assertEquals(ClickStatus.NOT_SENT, stale.status(), "the live baseline no longer matches the op precondition");
        assertEquals("RTS-INT-007", stale.diagnosticCode());
        assertEquals(0, h.bridge.sentOps);
        // The refused click asks for a resync read; after that a correct click still works.
        h.bridge.set(0, "minecraft:stone", 16);
        h.executor.read(rec);
        assertFalse(rec.resyncRequired());
        ClickOp retry = new ClickOp("retry", rec.identity(), 0, ClickKind.PICKUP, 0, "minecraft:stone", 16);
        assertEquals(ClickStatus.UNKNOWN, h.executor.click(rec, retry).status());
        h.bridge.accept(h.bridge.lastAction);
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        assertEquals(ClickStatus.ACCEPTED, rec.receiptByOpId().get("retry").status());
        assertEquals(1, h.bridge.sentOps);
    }

    @Test
    void craftingTablePickupAndQuickMoveResultAreReadbackVerified() {
        H h = new H(VanillaKind.CRAFTING_TABLE);
        h.bridge.set(0, "minecraft:furnace", 1);
        for (int i = 1; i <= 8; i++) h.bridge.set(i, "minecraft:cobblestone", 1);
        WindowSessionRecord rec = h.open();
        assertEquals(46, rec.identity().slotCount());
        assertEquals("723e737e3b457b99", rec.identity().layoutDigest());
        assertEquals(46, rec.lastSnapshot().slots().size());
        assertEquals("vanilla.crafting_table", rec.identity().containerType());

        // PICKUP of the crafting result (slot 0): cursor empty -> result stack moves to the cursor
        // and the grid is consumed; the server sends only S32(true), the client prediction is read back.
        ClickOp pick = new ClickOp("craft-pick", rec.identity(), 0, ClickKind.PICKUP, 0, "minecraft:furnace", 1);
        assertEquals(ClickStatus.UNKNOWN, h.executor.click(rec, pick).status());
        assertEquals(ClickStatus.UNKNOWN, rec.receiptByOpId().get("craft-pick").status());
        for (int i = 1; i <= 8; i++) h.bridge.set(i, "", 0);
        h.bridge.accept(h.bridge.lastAction);
        h.clock[0] = START + 2;
        h.executor.poll(h.clock[0]);
        ClickReceipt picked = rec.receiptByOpId().get("craft-pick");
        assertEquals(ClickStatus.ACCEPTED, picked.status());
        assertEquals(1, picked.acceptedCount());
        assertNull(picked.diagnosticCode());
        assertEquals("minecraft:furnace", h.bridge.cursor.itemToken());
        assertEquals(1, h.bridge.cursor.count());
        assertEquals(1, h.bridge.sentOps);

        // QUICK_MOVE of a refilled result slot: 4 planks go to the player inventory while the result
        // slot stays at 4 planks (another craft is possible) and the grid loses one log.
        h.clock[0] = START + 3;
        h.bridge.set(0, "minecraft:planks", 4);
        h.bridge.set(1, "minecraft:log", 2);
        h.bridge.set(10, "", 0);
        h.executor.read(rec);
        ClickOp quick = new ClickOp("craft-quick", rec.identity(), 0, ClickKind.QUICK_MOVE, 0, "minecraft:planks", 4);
        assertEquals(ClickStatus.UNKNOWN, h.executor.click(rec, quick).status());
        // Server result: planks 4 moved into player slot 10, result refilled to a fresh 4 planks,
        // grid consumed one log. Cursor is untouched by a shift-click.
        h.bridge.set(1, "minecraft:log", 1);
        h.bridge.set(10, "minecraft:planks", 4);
        h.bridge.accept(h.bridge.lastAction);
        h.clock[0] = START + 4;
        h.executor.poll(h.clock[0]);
        ClickReceipt quickReceipt = rec.receiptByOpId().get("craft-quick");
        assertEquals(ClickStatus.ACCEPTED, quickReceipt.status());
        assertEquals(4, quickReceipt.acceptedCount());
        assertNull(quickReceipt.diagnosticCode());
        assertEquals(2, h.bridge.sentOps);
        assertEquals(4, h.bridge.slots.get(0).count());
        assertEquals(1, h.bridge.slots.get(1).count());
        assertEquals(4, h.bridge.slots.get(10).count());
    }

    @Test
    void attemptToTreatUnownedOrForeignSessionReceiptsAsOursIsEmpty() {
        H h = new H();
        WindowSessionRecord rec = h.open();
        WindowSessionRecord foreign = new WindowSessionRecord("foreign", rec.target(), rec.identity());
        assertTrue(h.executor.receipt(foreign, "anything").isEmpty());
        assertTrue(h.executor.receipt(null, "anything").isEmpty());
        assertTrue(h.executor.receipt(rec, null).isEmpty());
        ClickReceipt denied = h.executor.click(foreign, h.pickup(rec, "x", 0, "", 0));
        assertEquals(ClickStatus.NOT_SENT, denied.status(), "a foreign session is never clickable");
        assertEquals("RTS-INT-007", denied.diagnosticCode());
        assertEquals(0, h.bridge.sentOps);
        assertThrows(IllegalArgumentException.class, () -> h.executor.click(rec, null));
    }
}
