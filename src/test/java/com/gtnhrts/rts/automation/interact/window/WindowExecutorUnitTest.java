package com.gtnhrts.rts.automation.interact.window;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaKind;
import com.gtnhrts.rts.automation.storage.vanilla.VanillaSlotLayouts;
import java.util.*;
import org.junit.jupiter.api.Test;

final class WindowExecutorUnitTest {
    private static InteractionTarget target() { return new InteractionTarget(new WorldPos(0, new BlockPos(1, 2, 3)), BlockFace.UP, "vanilla.chest", Set.of(), 4500); }
    @Test void policyDefaultsAndValidationStayTickBased() {
        WindowExecutorPolicy p = WindowExecutorPolicy.defaults();
        assertEquals(20L, p.clickTimeoutTicks()); assertEquals(10L, p.closeTimeoutTicks()); assertEquals(2, p.maxSnapshotAgeTicks()); assertEquals(256, p.maxSeenOps()); assertEquals(4500, p.defaultMaxReachMm());
        assertThrows(IllegalArgumentException.class, () -> new WindowExecutorPolicy(0, 10, 2, 256, 4500));
        assertThrows(IllegalArgumentException.class, () -> new WindowExecutorPolicy(20, -1, 2, 256, 4500));
        assertThrows(IllegalArgumentException.class, () -> new WindowExecutorPolicy(20, 10, 2, 0, 4500));
        assertThrows(IllegalArgumentException.class, () -> new WindowExecutorPolicy(20, 10, 2, 256, 0));
    }
    @Test void placeholderSessionRecordsAreMutableOnlyInsidePackageAndReceiptsStayAddOnly() {
        InteractionTarget t = target(); WindowIdentity placeholder = new WindowIdentity(t.pos(), t.expectedType(), 0, 1, 0, "");
        WindowSessionRecord rec = new WindowSessionRecord("session-1", t, placeholder);
        assertEquals(SessionState.OPENING, rec.state()); assertEquals(placeholder, rec.identity()); assertTrue(rec.receiptByOpId().isEmpty()); assertTrue(rec.lastSnapshot() == null); assertEquals(-1L, rec.openedAtTick());
        Observation o = new Observation(4, 1, "test", Confidence.OBSERVED);
        ClickReceipt receipt = new ClickReceipt("op-1", ClickStatus.UNKNOWN, 0, placeholder, o, "RTS-INT-009");
        rec.receipt(receipt); rec.resyncRequired(true); rec.openAttempts(2); rec.openedAtTick(4); rec.state(SessionState.CONFIRMED); rec.identity(new WindowIdentity(t.pos(), t.expectedType(), 7, 1, 27, "layout"));
        assertEquals(receipt, rec.receiptByOpId().get("op-1")); assertTrue(rec.resyncRequired()); assertEquals(2, rec.openAttempts()); assertEquals(4L, rec.openedAtTick()); assertEquals(7, rec.identity().windowId());
        assertThrows(UnsupportedOperationException.class, () -> rec.receiptByOpId().clear());
        assertFalse(rec.isProvisional("op-1")); assertTrue(rec.provisionalOpIds().isEmpty());
        ClickReceipt provisional = new ClickReceipt("op-pending", ClickStatus.UNKNOWN, 0, rec.identity(), new Observation(4, 1, "test", Confidence.UNKNOWN), "RTS-INT-009");
        rec.receipt(provisional, true); assertTrue(rec.isProvisional("op-pending")); assertEquals(Set.of("op-pending"), rec.provisionalOpIds());
        ClickReceipt finalTimeout = new ClickReceipt("op-pending", ClickStatus.TIMEOUT, 0, rec.identity(), o, "RTS-INT-009");
        rec.receipt(finalTimeout, false); assertFalse(rec.isProvisional("op-pending")); assertEquals(finalTimeout, rec.receiptByOpId().get("op-pending")); assertTrue(rec.provisionalOpIds().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> rec.provisionalOpIds().add("x"));
        WindowSessionRecord other = new WindowSessionRecord("session-2", t, placeholder); assertNotEquals(rec.identity(), other.identity());
    }
    @Test void evidenceAndReceiptShapesRejectUnsafeMetadata() {
        InteractionTarget t = target(); WindowIdentity id = new WindowIdentity(t.pos(), t.expectedType(), 7, 1, 27, "layout");
        WindowEvidence row = new WindowEvidence("session-1", id, "op-1", ClickKind.PICKUP, ClickStatus.ACCEPTED, 3, 44);
        assertFalse(row.provisional());
        WindowEvidence pending = new WindowEvidence("session-1", id, "op-1", ClickKind.PICKUP, ClickStatus.UNKNOWN, 0, 44, true);
        assertTrue(pending.provisional()); assertThrows(IllegalArgumentException.class, () -> new WindowEvidence("s", id, "op", ClickKind.PICKUP, ClickStatus.TIMEOUT, 0, 0, true));
        assertEquals(3, row.acceptedCount()); assertFalse(row.toString().contains("minecraft:stone")); assertFalse(row.toString().contains("player"));
        assertThrows(IllegalArgumentException.class, () -> new WindowEvidence("", id, null, ClickKind.PICKUP, ClickStatus.NOT_SENT, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new WindowEvidence("s", id, "op", null, ClickStatus.ACCEPTED, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new WindowEvidence("s", id, "op", ClickKind.PICKUP, ClickStatus.ACCEPTED, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new ClickReceipt("", ClickStatus.ACCEPTED, 1, id, new Observation(0, 0, "x", Confidence.UNKNOWN), null));
        assertThrows(IllegalArgumentException.class, () -> new ClickReceipt("op", ClickStatus.ACCEPTED, -1, id, new Observation(0, 0, "x", Confidence.UNKNOWN), null));
    }
    @Test void realMcBridgeIsPureVanillaAdapterAndFailsClosedWithoutClientHandle() {
        McWindowGameBridge bridge = new McWindowGameBridge(null); InteractionTarget chest = target();
        assertEquals(VanillaSlotLayouts.expectedLayoutDigest(VanillaKind.CHEST), bridge.layoutDigestFor(chest));
        assertThrows(IllegalArgumentException.class, () -> bridge.layoutDigestFor(new InteractionTarget(chest.pos(), chest.face(), "drawer", Set.of(), 4500)));
        assertTrue(bridge.inspectTarget(chest).isEmpty(), "no Minecraft handle must never inspect a world");
        assertThrows(IllegalStateException.class, () -> bridge.activate(chest, 1L));
        WindowSnapshot snapshot = bridge.readSnapshot(chest, 1L);
        assertEquals(0, snapshot.identity().windowId()); assertEquals(0L, snapshot.identity().openSeq()); assertEquals(0, snapshot.slots().size());
        assertEquals(Confidence.UNKNOWN, snapshot.observation().confidence()); assertFalse(snapshot.fullySynced());
        assertFalse(bridge.windowOwnedBy(snapshot.identity()));
        ClickOp op = new ClickOp("no-client-op", snapshot.identity(), 0, ClickKind.PICKUP, 0, "minecraft:stone", 1);
        assertTrue(bridge.clickOutcome(op).isEmpty());
        assertThrows(IllegalStateException.class, () -> bridge.sendClick(op));
        assertThrows(IllegalStateException.class, () -> bridge.closeOwnedWindow(snapshot.identity()));
    }
}
