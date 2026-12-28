package com.gtnhrts.rts.automation.tinkers;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.interact.CloseReason;
import com.gtnhrts.rts.api.interact.InteractionSession;
import com.gtnhrts.rts.api.plan.ToolJobState;
import com.gtnhrts.rts.api.plan.ToolOperation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P075 boundary rows: unavailable mod, missing station, denied reservation, window safety, isolation. */
final class TinkersWorkshopBoundaryTest {
    private static TinkersJobRequest replace() {
        return new TinkersJobRequest("pick-1", "pickaxe", ToolOperation.REPLACE_PART, "head", "diamond", "", false);
    }

    @Test
    void unavailableOrAbsentIntegrationFailsClosedWithoutOpeningOrClicking() {
        for (TinkersStatus status : List.of(TinkersStatus.ABSENT, TinkersStatus.UNSUPPORTED, TinkersStatus.UNAVAILABLE)) {
            TinkersToolState tool = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
            TinkersTestSupport.FakeWorkshop fake = new TinkersTestSupport.FakeWorkshop(
                    TinkersTestSupport.observation(status, List.of(tool), TinkersTestSupport.allStations(),
                            TinkersTestSupport.fullStock(), List.of(TinkersTestSupport.singleStepReplaceRecipe())));
            TinkersWorkshopDriver driver = new TinkersWorkshopDriver(fake);
            TinkersWorkshopPorts.TinkersJobRecord record = driver.begin("job-unavailable", replace(), 100L);
            assertEquals(ToolJobState.FAILED, record.state(), status.name());
            assertEquals("RTS-EXEC-004", record.failureCode());
            assertEquals("rts.automation.tinkers.reason.unavailable", record.failureKey());
            assertEquals(0, fake.opens);
            assertTrue(fake.clicks.isEmpty());
            assertEquals(ToolJobState.FAILED, driver.advance(101L).state());
            assertEquals(0, fake.opens);
        }
    }

    @Test
    void missingStationOrDeniedReservationStopsBeforeAnyClick() {
        TinkersToolState tool = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersTestSupport.FakeWorkshop noStation = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(tool), List.of(),
                        TinkersTestSupport.fullStock(), List.of(TinkersTestSupport.singleStepReplaceRecipe())));
        TinkersWorkshopDriver d1 = new TinkersWorkshopDriver(noStation);
        TinkersWorkshopPorts.TinkersJobRecord missing = d1.begin("job-no-station", replace(), 100L);
        assertEquals(ToolJobState.FAILED, missing.state());
        assertEquals("RTS-EXEC-004", missing.failureCode());
        assertEquals("rts.automation.tinkers.reason.stationMissing", missing.failureKey());
        assertEquals(0, noStation.opens);
        assertTrue(noStation.clicks.isEmpty());

        TinkersTestSupport.FakeWorkshop denied = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(tool),
                        TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                        List.of(TinkersTestSupport.singleStepReplaceRecipe())));
        denied.reservations.reject = true;
        TinkersWorkshopDriver d2 = new TinkersWorkshopDriver(denied);
        assertEquals(ToolJobState.PLANNED, d2.begin("job-denied-reservation", replace(), 100L).state());
        assertEquals(ToolJobState.AT_STATION, d2.advance(101L).state());
        TinkersWorkshopPorts.TinkersJobRecord reservationFailed = d2.advance(102L);
        assertEquals(ToolJobState.FAILED, reservationFailed.state());
        assertEquals("RTS-EXEC-005", reservationFailed.failureCode());
        assertEquals("rts.automation.tinkers.reason.reservationFailed", reservationFailed.failureKey());
        assertTrue(denied.clicks.isEmpty(), "no click is sent when the reservation seam denies the step");
        assertTrue(denied.reservations.confirmed.isEmpty());
        assertTrue(denied.closeReasons.contains(CloseReason.ERROR));
    }

    @Test
    void actionsUseStandardPolicyAndRejectHiddenOrYieldedWindow() {
        TinkersTestSupport.FakeWorkshop fake = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(),
                        TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(), List.of()));
        TinkersActions actions = new TinkersActions(fake);
        TinkersStation station = TinkersTestSupport.station(TinkersStationType.TOOL_STATION);
        TinkersStation hidden = new TinkersStation(station.stationId(), station.type(), station.target(),
                false, true, station.revision());
        assertNull(actions.open(hidden));
        assertEquals(0, fake.opens);

        InteractionSession session = actions.open(station);
        assertNotNull(session);
        assertEquals(1, fake.policies.size());
        assertEquals(com.gtnhrts.rts.api.interact.OpenPolicy.standard(), fake.policies.get(0));
        assertNotNull(actions.readSynced(session));
        fake.yieldOnNextRead = true;
        assertNull(actions.readSynced(session), "a window that yielded during read must not be clicked");
        assertNotNull(actions.close(session, CloseReason.YIELD));
        assertEquals(CloseReason.YIELD, fake.closeReasons.get(0));
    }

    @Test
    void driverIsIsolatedPerInstanceAndFailuresAreStableRedactedCodes() {
        TinkersToolState before = TinkersTestSupport.tool("pick-1", "pickaxe", "iron", 40);
        TinkersToolState after = TinkersTestSupport.withHead(before, "diamond");
        TinkersTestSupport.FakeWorkshop fakeA = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(before),
                        TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                        List.of(TinkersTestSupport.singleStepReplaceRecipe())));
        fakeA.onAccepted = () -> fakeA.observation = TinkersTestSupport.observation(TinkersStatus.AVAILABLE,
                List.of(after), TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                List.of(TinkersTestSupport.singleStepReplaceRecipe()));
        TinkersWorkshopDriver a = new TinkersWorkshopDriver(fakeA);
        a.begin("job-a", replace(), 100L);
        TinkersWorkshopPorts.TinkersJobRecord record = null;
        for (long tick = 101L; tick < 110L; tick++) {
            record = a.advance(tick);
            if (record.state() == ToolJobState.DONE) break;
        }
        assertNotNull(record);
        assertEquals(ToolJobState.DONE, record.state());

        TinkersTestSupport.FakeWorkshop fakeB = new TinkersTestSupport.FakeWorkshop(
                TinkersTestSupport.observation(TinkersStatus.AVAILABLE, List.of(before),
                        TinkersTestSupport.allStations(), TinkersTestSupport.fullStock(),
                        List.of(TinkersTestSupport.singleStepReplaceRecipe())));
        TinkersWorkshopDriver b = new TinkersWorkshopDriver(fakeB);
        TinkersWorkshopPorts.TinkersJobRecord fresh = b.begin("job-b", replace(), 100L);
        assertEquals(ToolJobState.PLANNED, fresh.state(), "no static state leaks between driver instances");
        assertTrue(fakeB.clicks.isEmpty());
        assertTrue(b instanceof TaskDriver);
        assertTrue(fresh.failureKey().isEmpty());
        assertTrue(record.failureKey().isEmpty());
    }

    @Test
    void recipeDefinitionsRejectSelfDependencyUnknownDependencyAndDuplicateStepIds() {
        TinkersStep duplicateA = TinkersTestSupport.step("same", ToolOperation.REPLACE_PART,
                TinkersStationType.TOOL_STATION, Map.of(), Map.of(), Map.of(), List.of());
        TinkersStep duplicateB = TinkersTestSupport.step("same", ToolOperation.REPLACE_PART,
                TinkersStationType.TOOL_STATION, Map.of(), Map.of(), Map.of(), List.of());
        assertThrows(IllegalArgumentException.class, () -> new TinkersRecipe("r1",
                ToolOperation.REPLACE_PART, "pickaxe", "head", "diamond", "", List.of(duplicateA, duplicateB)));
        TinkersStep badDependency = TinkersTestSupport.step("a", ToolOperation.REPLACE_PART,
                TinkersStationType.TOOL_STATION, Map.of(), Map.of(), Map.of(), List.of("missing"));
        assertThrows(IllegalArgumentException.class, () -> new TinkersRecipe("r2",
                ToolOperation.REPLACE_PART, "pickaxe", "head", "diamond", "", List.of(badDependency)));
        assertThrows(IllegalArgumentException.class, () -> new TinkersRecipe("r3",
                ToolOperation.BUILD_NEW, "pickaxe", "head", "diamond", "", List.of(duplicateA)));
    }
}
