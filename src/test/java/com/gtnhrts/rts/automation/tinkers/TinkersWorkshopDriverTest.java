package com.gtnhrts.rts.automation.tinkers;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.interact.ClickOp;
import com.gtnhrts.rts.api.interact.ClickStatus;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.OpenPolicy;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.plan.ToolJobState;
import com.gtnhrts.rts.api.plan.ToolOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/** P075 driver: receipt-driven execution, read-back verification, yield/pause/cancel/recovery. */
final class TinkersWorkshopDriverTest {
    private static TinkersTestSupport.FakeWorkshop replaceFake(TinkersToolState before, TinkersToolState after) {
        TinkersTestSupport.FakeWorkshop fake = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(before),
                        TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                        List.of(TinkersTestSupport.singleStepReplaceRecipe())));
        fake.onAccepted = () -> fake.observation = TinkersTestSupport.observation(TinkersStatus.AVAILABLE,
                List.of(after), TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                List.of(TinkersTestSupport.singleStepReplaceRecipe()));
        return fake;
    }

    private static TinkersJobRequest replace(String toolId) {
        return new TinkersJobRequest(toolId, "pickaxe", ToolOperation.REPLACE_PART, "head", "diamond", "", false);
    }

    @Test
    void replacementIsOnlyDoneAfterVerifiedReadBackAndAcceptedClickIsNotSuccess() {
        TinkersToolState before = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersToolState after = TinkersTestSupport.withHead(before, "diamond");
        TinkersTestSupport.FakeWorkshop fake = replaceFake(before, after);
        TinkersWorkshopDriver driver = new TinkersWorkshopDriver(fake);

        TinkersWorkshopPorts.TinkersJobRecord started = driver.begin("job-replace", replace("pick-1"), 100L);
        assertEquals(ToolJobState.PLANNED, started.state());
        assertEquals(0, fake.clicks.size());
        assertEquals(OpenPolicy.standard(), OpenPolicy.standard());

        assertEquals(ToolJobState.AT_STATION, driver.advance(101L).state());
        assertEquals(1, fake.opens);
        assertEquals(OpenPolicy.standard(), fake.policies.get(0));
        assertEquals(0, fake.clicks.size());

        TinkersWorkshopPorts.TinkersJobRecord executing = driver.advance(102L);
        assertEquals(ToolJobState.EXECUTING, executing.state(), "ACCEPTED is only process evidence");
        assertEquals(1, fake.clicks.size());
        ClickOp click = fake.clicks.get(0);
        assertEquals(0, click.slot());
        assertEquals(1, click.expectedCount());
        assertEquals("slot-token-0", click.expectedItemToken());
        assertEquals(executing.pendingOpId(), click.opId());
        assertTrue(executing.receipts().isEmpty());
        assertTrue(fake.reservations.confirmed.isEmpty(), "reservation is not consumed before verified read-back");

        assertEquals(ToolJobState.VERIFY_OUTPUT, driver.advance(103L).state());
        assertTrue(fake.reservations.confirmed.isEmpty());

        TinkersWorkshopPorts.TinkersJobRecord done = driver.advance(104L);
        assertEquals(ToolJobState.DONE, done.state());
        assertEquals(List.of("job-replace:0"), fake.reservations.confirmed);
        assertEquals(1, done.receipts().size());
        Receipt receipt = done.receipts().get(0);
        assertEquals(ReceiptStatus.CONFIRMED, receipt.status());
        assertEquals(ReceiptKind.COLLECT, receipt.kind());
        assertEquals(1, receipt.observed());
        assertEquals("tinkers:TOOL_STATION", receipt.sourceRef());
        assertEquals("rts.automation.tinkers.receipt.verified", receipt.evidence());
        assertTrue(fake.closeReasons.contains(CloseReason.NORMAL));
        assertEquals(ToolJobState.DONE, driver.advance(105L).state());
        assertEquals(1, fake.clicks.size(), "a completed job never sends another click");
        assertEquals(ToolJobState.DONE, fake.journal.load("job-replace").orElseThrow().state());
    }

    @Test
    void newBuildNeedsExplicitConfirmationAndThenVerifiesNewPickableTool() {
        TinkersTestSupport.FakeWorkshop denied = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(),
                        TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                        List.of(TinkersTestSupport.singleStepNewBuildRecipe())));
        TinkersWorkshopDriver d1 = new TinkersWorkshopDriver(denied);
        TinkersWorkshopPorts.TinkersJobRecord refused = d1.begin("job-new-denied",
                new TinkersJobRequest("", "pickaxe", ToolOperation.BUILD_NEW, "", "", "", false), 100L);
        assertEquals(ToolJobState.FAILED, refused.state());
        assertEquals("RTS-EXEC-029", refused.failureCode());
        assertEquals("rts.automation.tinkers.reason.newBuildNeedsConfirmation", refused.failureKey());
        assertEquals(0, denied.opens);
        assertTrue(denied.clicks.isEmpty());

        TinkersTestSupport.FakeWorkshop allowed = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(),
                        TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                        List.of(TinkersTestSupport.singleStepNewBuildRecipe())));
        allowed.onAccepted = () -> allowed.observation = TinkersTestSupport.observation(TinkersStatus.AVAILABLE,
                List.of(TinkersTestSupport.tool("new-pick-1", "pickaxe", "diamond", 100)),
                TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                List.of(TinkersTestSupport.singleStepNewBuildRecipe()));
        TinkersWorkshopDriver d2 = new TinkersWorkshopDriver(allowed);
        assertEquals(ToolJobState.PLANNED, d2.begin("job-new", new TinkersJobRequest("", "pickaxe",
                ToolOperation.BUILD_NEW, "", "", "", true), 100L).state());
        TinkersWorkshopPorts.TinkersJobRecord record = null;
        for (long tick = 101L; tick <= 110L; tick++) {
            record = d2.advance(tick);
            if (record.state() == ToolJobState.DONE) break;
        }
        assertNotNull(record);
        assertEquals(ToolJobState.DONE, record.state());
        assertEquals(1, record.receipts().size());
        assertEquals("tinkers:TOOL_STATION", record.receipts().get(0).sourceRef());
        assertEquals(1, allowed.clicks.size());
    }

    @Test
    void upgradeMapsToReplacePartAndVerifiesModifierIncrease() {
        TinkersToolState before = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersToolState after = TinkersTestSupport.withModifier(before, "diamond", 1);
        TinkersTestSupport.FakeWorkshop fake = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(before),
                        TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                        List.of(TinkersTestSupport.upgradeRecipe())));
        fake.onAccepted = () -> fake.observation = TinkersTestSupport.observation(TinkersStatus.AVAILABLE,
                List.of(after), TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                List.of(TinkersTestSupport.upgradeRecipe()));
        TinkersWorkshopDriver driver = new TinkersWorkshopDriver(fake);
        assertEquals(ToolJobState.PLANNED, driver.begin("job-upgrade", new TinkersJobRequest("pick-1",
                "pickaxe", ToolOperation.REPLACE_PART, "", "", "diamond", false), 100L).state());
        TinkersWorkshopPorts.TinkersJobRecord record = null;
        for (long tick = 101L; tick <= 110L; tick++) {
            record = driver.advance(tick);
            if (!record.active()) break;
        }
        assertNotNull(record);
        assertEquals(ToolJobState.DONE, record.state());
        assertEquals(ToolOperation.REPLACE_PART, record.operation());
        assertEquals(1, record.receipts().size());
    }

    @Test
    void acceptedClickWithoutReadBackChangeFailsWithoutReplayOrConsumingReservation() {
        TinkersToolState before = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersTestSupport.FakeWorkshop fake = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(before),
                        TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                        List.of(TinkersTestSupport.singleStepReplaceRecipe())));
        // The fake accepts the click but never changes the observed tool.
        TinkersWorkshopDriver driver = new TinkersWorkshopDriver(fake);
        assertEquals(ToolJobState.PLANNED, driver.begin("job-verify", replace("pick-1"), 100L).state());
        assertEquals(ToolJobState.AT_STATION, driver.advance(101L).state());
        assertEquals(ToolJobState.EXECUTING, driver.advance(102L).state());
        assertEquals(ToolJobState.VERIFY_OUTPUT, driver.advance(103L).state());
        TinkersWorkshopPorts.TinkersJobRecord failed = driver.advance(104L);
        assertEquals(ToolJobState.FAILED, failed.state());
        assertEquals("RTS-EXEC-008", failed.failureCode());
        assertEquals("rts.automation.tinkers.reason.verifyFailed", failed.failureKey());
        assertTrue(failed.receipts().isEmpty());
        assertTrue(fake.reservations.confirmed.isEmpty(), "unconfirmed reservation is not consumed");
        assertTrue(fake.reservations.active.contains("job-verify:0"), "unknown consumption stays reserved for audit");
        assertEquals(1, fake.clicks.size());
        assertEquals(ToolJobState.FAILED, driver.advance(105L).state());
        assertEquals(1, fake.clicks.size(), "failed verification is never replayed");
    }

    @Test
    void rejectedPartialTimeoutAndUnknownClicksStopAndNeverRetry() {
        for (ClickStatus status : List.of(ClickStatus.REJECTED, ClickStatus.NOT_SENT, ClickStatus.PARTIAL,
                ClickStatus.TIMEOUT, ClickStatus.UNKNOWN)) {
            TinkersToolState before = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
            TinkersTestSupport.FakeWorkshop fake = replaceFake(before, before);
            fake.nextStatus = status;
            TinkersWorkshopDriver driver = new TinkersWorkshopDriver(fake);
            assertEquals(ToolJobState.PLANNED, driver.begin("job-" + status, replace("pick-1"), 100L).state());
            assertEquals(ToolJobState.AT_STATION, driver.advance(101L).state());
            TinkersWorkshopPorts.TinkersJobRecord failed = driver.advance(102L);
            assertEquals(ToolJobState.FAILED, failed.state(), "click " + status + " must fail closed");
            assertEquals(1, fake.clicks.size());
            assertTrue(failed.receipts().isEmpty());
            assertTrue(fake.reservations.confirmed.isEmpty());
            if (status == ClickStatus.PARTIAL) {
                assertEquals("RTS-EXEC-009", failed.failureCode());
                assertEquals("rts.automation.tinkers.reason.clickPartial", failed.failureKey());
            } else if (status == ClickStatus.REJECTED || status == ClickStatus.NOT_SENT) {
                assertEquals("RTS-EXEC-008", failed.failureCode());
                assertEquals("rts.automation.tinkers.reason.clickRejected", failed.failureKey());
            } else {
                assertEquals("RTS-EXEC-008", failed.failureCode());
                assertEquals("rts.automation.tinkers.reason.clickUnknown", failed.failureKey());
            }
            assertEquals(ToolJobState.FAILED, driver.advance(103L).state());
            assertEquals(1, fake.clicks.size(), "no automatic retry for " + status);
            assertNotNull(fake.journal.load("job-" + status).orElseThrow());
        }
    }

    @Test
    void yieldedWindowResetsToReadAgainAndPauseStopsDispatchUntilResume() {
        TinkersToolState before = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersToolState after = TinkersTestSupport.withHead(before, "diamond");
        TinkersTestSupport.FakeWorkshop fake = replaceFake(before, after);
        TinkersWorkshopDriver driver = new TinkersWorkshopDriver(fake);
        driver.begin("job-yield", replace("pick-1"), 100L);
        assertEquals(ToolJobState.AT_STATION, driver.advance(101L).state());
        fake.yieldOnNextRead = true;
        TinkersWorkshopPorts.TinkersJobRecord yielded = driver.advance(102L);
        assertEquals(ToolJobState.PLANNED, yielded.state());
        assertEquals("rts.automation.tinkers.reason.windowNotReady", yielded.failureKey());
        assertTrue(fake.clicks.isEmpty(), "a yielded window never receives a click");
        assertTrue(fake.closeReasons.contains(CloseReason.YIELD));
        assertEquals(ToolJobState.AT_STATION, driver.advance(103L).state(), "it reopens and re-reads");
        assertEquals(2, fake.opens);

        driver.pause();
        assertEquals(ToolJobState.AT_STATION, driver.advance(104L).state());
        assertTrue(fake.clicks.isEmpty(), "paused driver dispatches nothing");
        driver.resume();
        assertEquals(ToolJobState.EXECUTING, driver.advance(105L).state());
        assertEquals(1, fake.clicks.size());
    }

    @Test
    void cancelWithoutClickReleasesAndCancelAfterAcceptedClickNeverReplays() {
        TinkersToolState before = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersTestSupport.FakeWorkshop fresh = replaceFake(before, before);
        TinkersWorkshopDriver idle = new TinkersWorkshopDriver(fresh);
        idle.begin("job-cancel-idle", replace("pick-1"), 100L);
        TinkersWorkshopPorts.TinkersJobRecord cancelled = idle.cancel(101L);
        assertEquals(ToolJobState.FAILED, cancelled.state());
        assertEquals("RTS-EXEC-027", cancelled.failureCode());
        assertEquals("rts.automation.tinkers.reason.cancelled", cancelled.failureKey());
        assertTrue(fresh.clicks.isEmpty());

        TinkersTestSupport.FakeWorkshop fake = replaceFake(before, TinkersTestSupport.withHead(before, "diamond"));
        TinkersWorkshopDriver driver = new TinkersWorkshopDriver(fake);
        driver.begin("job-cancel-after", replace("pick-1"), 100L);
        driver.advance(101L);
        assertEquals(ToolJobState.EXECUTING, driver.advance(102L).state());
        TinkersWorkshopPorts.TinkersJobRecord stopped = driver.cancel(103L);
        assertEquals(ToolJobState.FAILED, stopped.state());
        assertEquals(1, fake.clicks.size());
        assertTrue(fake.reservations.confirmed.isEmpty(), "cancel never confirms consumed stock");
        assertTrue(fake.reservations.active.contains("job-cancel-after:0"),
                "a sent click leaves its reservation for audit instead of silently releasing");
        assertEquals(ToolJobState.FAILED, driver.advance(104L).state());
        assertEquals(1, fake.clicks.size());
    }

    @Test
    void recoveryReadsRealityAndNeverReplaysPendingClick() {
        TinkersToolState before = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersToolState after = TinkersTestSupport.withHead(before, "diamond");
        TinkersTestSupport.FakeWorkshop fake = replaceFake(before, after);
        TinkersWorkshopDriver original = new TinkersWorkshopDriver(fake);
        original.begin("job-recover", replace("pick-1"), 100L);
        original.advance(101L);
        assertEquals(ToolJobState.EXECUTING, original.advance(102L).state());
        assertEquals(1, fake.clicks.size());
        TinkersWorkshopDriver reloaded = new TinkersWorkshopDriver(fake);
        TinkersWorkshopPorts.TinkersJobRecord recovered = reloaded.recover("job-recover", 200L);
        assertNotNull(recovered);
        assertEquals(ToolJobState.FAILED, recovered.state());
        assertEquals("RTS-EXEC-025", recovered.failureCode());
        assertEquals("rts.automation.tinkers.reason.recoveryAttention", recovered.failureKey());
        assertEquals(1, fake.clicks.size(), "pending click is never sent again after reload");
        assertEquals(ToolJobState.FAILED, reloaded.advance(201L).state());
        assertEquals(1, fake.clicks.size());
        assertNull(reloaded.recover("missing-job", 202L));

        TinkersTestSupport.FakeWorkshop cleanFake = replaceFake(before, after);
        TinkersWorkshopDriver originalClean = new TinkersWorkshopDriver(cleanFake);
        originalClean.begin("job-clean", replace("pick-1"), 100L);
        TinkersWorkshopDriver cleanReload = new TinkersWorkshopDriver(cleanFake);
        TinkersWorkshopPorts.TinkersJobRecord clean = cleanReload.recover("job-clean", 200L);
        assertNotNull(clean);
        assertEquals(ToolJobState.PLANNED, clean.state());
        assertEquals(0, cleanFake.clicks.size());
        assertEquals(ToolJobState.AT_STATION, cleanReload.advance(201L).state());
        assertEquals(1, cleanFake.opens);
    }

    @Test
    void taskDriverKindIsStable() {
        assertEquals("tinkers.workshop", TinkersWorkshopDriver.KIND.id());
        assertEquals("rts.automation.tinkers.task.title", TinkersWorkshopDriver.TITLE_KEY);
    }
}
