package com.gtnhrts.rts.test.autocore.transfer;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.resource.*;
import com.gtnhrts.rts.api.storage.*;
import com.gtnhrts.rts.api.world.BlockFace;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.api.world.WorldPos;
import com.gtnhrts.rts.autocore.transfer.exec.*;
import java.util.*;
import org.junit.jupiter.api.Test;

/** C02 receipt invariants and the frozen per-step readback classification table. */
final class TransferReceiptTest {
    private static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    private static final SlotRef FROM = new SlotRef(new StorageId("chest"), 0), TO = new SlotRef(new StorageId("player"), 2);
    private static final WindowIdentity WINDOW = new WindowIdentity(new WorldPos(0, new BlockPos(0, 0, 0)), "vanilla.chest", 7, 1, 63, "layout");
    private static TransferStep step() { return new TransferStep(0, FROM, TO, STONE, 6, Unit.COUNT, false); }
    private static StepGesture fullGesture() { return new StepGesture(0, List.of(new ClickIntent(ClickKind.PICKUP, 0, 0, STONE.canonical(), 6), new ClickIntent(ClickKind.PLACE, 2, 0, STONE.canonical(), 6)), null); }
    private static ClickReceipt click(String status, int accepted, String code, long tick) {
        return new ClickReceipt("plan#0#0", ClickStatus.valueOf(status), accepted, WINDOW, new Observation(tick, 1, "unit", com.gtnhrts.rts.api.world.Confidence.OBSERVED), code);
    }
    private static StepObservation obs(long sourceBefore, long sourceAfter, long destBefore, long destAfter, String cursor, int cursorCount, List<ClickReceipt> clicks, boolean confirmed, boolean lost, long tick) {
        return new StepObservation(0, sourceBefore, sourceAfter, destBefore, destAfter, "", 0, cursor, cursorCount, clicks, confirmed, lost, tick, false);
    }
    @Test void receiptBoundsAllowPartialAndLostButRejectOvercount() {
        Map<String,String> ev = Map.of("k", "v");
        TransferReceipt r = new TransferReceipt("p@0", 0, STONE, 6, 2, 4, ReceiptState.LOST, ev, 12);
        assertEquals(6, r.confirmedAmount() + r.lostAmount()); assertEquals("v", r.evidence().get("k"));
        assertThrows(IllegalArgumentException.class, () -> new TransferReceipt("p@0", 0, STONE, 6, 5, 2, ReceiptState.LOST, ev, 12));
        assertThrows(IllegalArgumentException.class, () -> new TransferReceipt("p@0", 0, STONE, 6, -1, 0, ReceiptState.CONFIRMED, ev, 12));
        assertThrows(IllegalArgumentException.class, () -> new TransferReceipt("", 0, STONE, 6, 0, 0, ReceiptState.CANCELLED, ev, 12));
        assertThrows(IllegalArgumentException.class, () -> new TransferReceipt("p@0", 0, STONE, 6, 0, 0, ReceiptState.CANCELLED, ev, -1));
        assertThrows(UnsupportedOperationException.class, () -> r.evidence().put("x", "y"));
        TransferResult result = new TransferResult("p", TransferStatus.UNCERTAIN, List.of(r), "RTS-INT-009", "m", 12);
        assertEquals(1, result.receipts().size());
        TransferReceipt unconfirmed = new TransferReceipt("p@0", 0, STONE, 6, 0, 0, ReceiptState.UNCONFIRMED, ev, 12);
        assertThrows(IllegalArgumentException.class, () -> new TransferResult("p", TransferStatus.COMPLETED, List.of(unconfirmed), null, "m", 12));
    }
    @Test void verifiedWholeStepReadbackConfirmsExactRequestedAmount() {
        ReceiptClassifier classifier = new ReceiptClassifier();
        List<ClickReceipt> clicks = List.of(click("ACCEPTED", 6, null, 11), click("ACCEPTED", 6, null, 13));
        ReceiptClassifier.Classification c = classifier.classify("p", step(), fullGesture(), obs(6, 0, 0, 6, "", 0, clicks, true, false, 13), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.CONFIRMED, c.receipt().state()); assertNull(c.errorCode());
        assertEquals("p@0", c.receipt().receiptId()); assertEquals(6, c.receipt().confirmedAmount()); assertEquals(0, c.receipt().lostAmount());
        assertEquals("6", c.receipt().evidence().get("source_delta"));
        assertEquals("6", c.receipt().evidence().get("dest_delta"));
    }
    @Test void partialDestinationIncreaseIsPartialNotSuccess() {
        ReceiptClassifier.Classification c = new ReceiptClassifier().classify("p", step(), fullGesture(),
                obs(6, 4, 0, 2, "", 0, List.of(click("ACCEPTED", 6, null, 12)), true, false, 12), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.PARTIAL, c.receipt().state()); assertEquals(2, c.receipt().confirmedAmount()); assertEquals(0, c.receipt().lostAmount()); assertEquals("RTS-INT-015", c.errorCode());
    }
    @Test void sourceSixDestTwoCountsConfirmedTwoAndLostFour() {
        ReceiptClassifier.Classification c = new ReceiptClassifier().classify("p", step(), fullGesture(),
                obs(6, 0, 0, 2, "", 0, List.of(click("ACCEPTED", 6, null, 12)), true, false, 12), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.LOST, c.receipt().state()); assertEquals(2, c.receipt().confirmedAmount()); assertEquals(4, c.receipt().lostAmount()); assertEquals("RTS-RES-012", c.errorCode());
    }
    @Test void acceptedButNoObservedDeltaIsCancelledRejectedNoChangeUsesInt008() {
        ReceiptClassifier c = new ReceiptClassifier();
        ReceiptClassifier.Classification cancelled = c.classify("p", step(), fullGesture(), obs(6, 6, 0, 0, "", 0, List.of(click("REJECTED", 0, "RTS-INT-008", 12)), true, false, 12), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.CANCELLED, cancelled.receipt().state()); assertEquals("RTS-INT-008", cancelled.errorCode()); assertEquals(0, cancelled.receipt().confirmedAmount());
        ReceiptClassifier.Classification unsupported = c.classify("p", step(), StepGesture.unsupported(0, "RTS-RES-017"),
                obs(6, 6, 0, 0, "", 0, List.of(), true, false, 12), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.CANCELLED, unsupported.receipt().state()); assertEquals("RTS-RES-017", unsupported.errorCode());
    }
    @Test void timeoutOrUnknownReadbackNeverPromotesClientStateToConfirmed() {
        ReceiptClassifier c = new ReceiptClassifier();
        ReceiptClassifier.Classification timeout = c.classify("p", step(), fullGesture(), obs(6, 0, 0, 0, "", 0, List.of(click("TIMEOUT", 0, "RTS-INT-009", 20)), true, false, 20), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.UNCONFIRMED, timeout.receipt().state()); assertEquals("RTS-INT-009", timeout.errorCode()); assertEquals(0, timeout.receipt().confirmedAmount());
        ReceiptClassifier.Classification predicted = c.classify("p", step(), fullGesture(), obs(6, 0, 0, 6, "", 0, List.of(click("UNKNOWN", 0, "RTS-INT-009", 20)), true, false, 20), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.UNCONFIRMED, predicted.receipt().state(), "P041 SERVER_ACK_UNAVAILABLE client prediction is not success");
        assertEquals(0, predicted.receipt().confirmedAmount()); assertEquals("RTS-INT-009", predicted.errorCode());
    }
    @Test void leftoverCursorIsInt010UnconfirmedEvenIfDestinationChanged() {
        ReceiptClassifier.Classification c = new ReceiptClassifier().classify("p", step(), fullGesture(), obs(6, 2, 0, 2, STONE.canonical(), 2, List.of(click("PARTIAL", 2, "RTS-INT-015", 12)), true, false, 12), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.UNCONFIRMED, c.receipt().state()); assertEquals("RTS-INT-010", c.errorCode()); assertEquals(0, c.receipt().confirmedAmount());
    }
    @Test void windowLostDistinguishesSentUnknownFromUnsentCancelled() {
        ReceiptClassifier c = new ReceiptClassifier();
        ReceiptClassifier.Classification sent = c.classify("p", step(), fullGesture(), obs(6, 6, 0, 0, "", 0, List.of(click("UNKNOWN", 0, "RTS-INT-009", 12)), false, true, 12), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.UNCONFIRMED, sent.receipt().state()); assertEquals("RTS-INT-006", sent.errorCode());
        ReceiptClassifier.Classification unsent = c.classify("p", step(), fullGesture(), obs(6, 6, 0, 0, "", 0, List.of(), false, true, 12), TransferExecPolicy.defaults());
        assertEquals(ReceiptState.CANCELLED, unsent.receipt().state()); assertEquals("RTS-INT-006", unsent.errorCode());
    }
}
