package com.gtnhrts.rts.automation.production.driver;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.plan.*;
import org.junit.jupiter.api.Test;

final class ProductionDriverRecoveryTest {
    private static void tickUntil(DriverFixture f, String id, ProductionDriverImpl d, String callPrefix) {
        for (int i = 0; i < 20 && !f.calls.stream().anyMatch(s -> s.startsWith(callPrefix)); i++) { f.clock++; f.driver.tick(id); }
        assertTrue(f.calls.stream().anyMatch(s -> s.startsWith(callPrefix)), "fixture did not reach " + callPrefix);
    }
    @Test void pauseHaltsDispatchAndRetainsInFlightThenResumeContinuesWithoutRestartOrReplay() {
        DriverFixture f = new DriverFixture(); String id = "order-pause";
        tickUntil(f, id, f.driver, "advance:WAIT");
        assertEquals(OrderState.RUNNING, f.persisted(id).state()); int machineActions = (int) f.calls.stream().filter(s -> s.startsWith("advance:") || "dispatch".equals(s)).count(); int collects = (int) f.calls.stream().filter("collect"::equals).count();
        f.driver.pause(id); assertEquals(OrderState.PAUSED, f.persisted(id).state());
        for (int i = 0; i < 6; i++) { f.clock++; f.tick(id); }
        assertEquals(machineActions, f.calls.stream().filter(s -> s.startsWith("advance:") || "dispatch".equals(s)).count(), "paused driver issues no new machine phases or dispatch");
        assertTrue(f.calls.stream().anyMatch(s -> s.startsWith("finish:")), "already-touched run safely finishes through neutral seam");
        assertEquals(OrderState.PAUSED, f.persisted(id).state()); assertEquals(5, f.persisted(id).confirmedProduced(), "confirmed collection counts while paused but order stays paused");
        assertEquals(collects + 1, f.calls.stream().filter("collect"::equals).count());
        f.driver.resume(id); assertEquals(OrderState.RUNNING, f.persisted(id).state());
        f.clock++; f.tick(id); assertEquals(OrderState.COMPLETED, f.persisted(id).state()); assertEquals(5, f.persisted(id).confirmedProduced());
        assertEquals(1, f.calls.stream().filter("submit"::equals).count(), "pause/resume keeps the same plan, not replan");
        assertEquals(1, f.calls.stream().filter("collect"::equals).count(), "collection happened once after resume");
    }
    @Test void emergencyStopAndCancelRetainMachineLeftoverAndDoNotReplayOnLaterTicks() {
        DriverFixture f = new DriverFixture(); String id = "order-cancel";
        tickUntil(f, id, f.driver, "advance:WAIT");
        CancelReport report = f.driver.cancel(id);
        assertTrue(report.recoveryRequired()); assertTrue(report.machineLeftovers().stream().anyMatch(x -> x.startsWith(id + ":0:1:")));
        assertTrue(report.inFlightUnconfirmed().isEmpty()); assertTrue(report.outstandingOrders().isEmpty());
        assertEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state()); assertEquals(0, f.persisted(id).confirmedProduced());
        assertTrue(f.lifecycleCalls.stream().anyMatch(s -> s.startsWith("cancelled:true")));
        int calls = f.calls.size(); f.tick(id); f.clock++; f.tick(id); assertEquals(calls, f.calls.size());
        assertEquals(0, f.lifecycleCalls.stream().filter(s -> s.startsWith("progress") || s.startsWith("completed")).count());

        DriverFixture g = new DriverFixture(); String gid = "order-estop";
        tickUntil(g, gid, g.driver, "advance:WAIT"); int gCalls = g.calls.size();
        g.driver.emergencyStop(gid); assertEquals(OrderState.NEEDS_ATTENTION, g.persisted(gid).state());
        g.driver.resume(gid); assertEquals(OrderState.NEEDS_ATTENTION, g.persisted(gid).state(), "resume cannot bypass attention gate");
        g.tick(gid); g.clock++; g.tick(gid); assertEquals(gCalls, g.calls.size(), "emergency stop sends no new or replayed machine action");
        assertTrue(g.evidence.stream().anyMatch(s -> s.startsWith("RTS-EXEC-027")));
    }
    @Test void restartLoadsOnlyIntentThenRecoveringReplansLatestGenerationAndCompletesFresh() {
        DriverFixture f = new DriverFixture(); String id = "order-restart";
        tickUntil(f, id, f.driver, "advance:CONFIGURE");
        DriverPersistence.Record old = f.persistence.load(id).orElseThrow();
        assertEquals(OrderState.RUNNING, old.order().state()); assertEquals(0, old.order().confirmedProduced()); assertTrue(old.receipts().isEmpty());
        int oldAdvances = (int) f.calls.stream().filter(s -> s.startsWith("advance:")).count();
        String oldRunId = f.seen.stream().filter(r -> r.stationId().equals("station-a")).map(MachineRun::runId).findFirst().orElseThrow();
        ProductionDriverImpl restarted = new ProductionDriverImpl(f.wiring); f.clock++;
        restarted.tick(id);
        assertTrue(f.evidence.stream().anyMatch(s -> s.equals("RTS-EXEC-027:restart_requires_latest_replan")));
        assertEquals(2, f.calls.stream().filter("submit"::equals).count(), "restart uses latest snapshot via PlanService again, no cached Plan");
        assertEquals(OrderState.RUNNING, f.persisted(id).state()); assertEquals(2, f.persisted(id).planGeneration());
        assertEquals(oldAdvances, f.calls.stream().filter(s -> s.startsWith("advance:")).count(), "restart tick reacquires plan but does not advance old station run");
        for (int i = 0; i < 30 && f.persisted(id).state() != OrderState.COMPLETED && f.persisted(id).state() != OrderState.NEEDS_ATTENTION; i++) { f.clock++; restarted.tick(id); }
        assertEquals(OrderState.COMPLETED, f.persisted(id).state()); assertEquals(5, f.persisted(id).confirmedProduced());
        assertTrue(f.seen.stream().anyMatch(r -> r.runId().startsWith(id + ":0:2:") && !r.runId().equals(oldRunId)));
        assertTrue(f.seen.stream().allMatch(r -> r.claims().isEmpty()), "host adapter owns P068 claims; driver never fabricates a claim");
        assertEquals(1, f.calls.stream().filter("collect"::equals).count());
    }
    @Test void rejectedQueueBindingNeverReportsCompletedAndSavesNoPlanObjects() {
        DriverFixture f = new DriverFixture(); f.rejectLifecycle = true; String id = "order-binding";
        f.driveToComplete(id);
        assertEquals(OrderState.NEEDS_ATTENTION, f.persisted(id).state());
        assertTrue(f.evidence.stream().anyMatch(s -> s.startsWith("RTS-EXEC-030")));
        assertTrue(f.lifecycleCalls.stream().noneMatch(s -> s.startsWith("completed")));
        f.calls.clear(); f.tick(id); assertTrue(f.calls.isEmpty(), "rejected binding stops new machine actions");
        DriverPersistence.Record record = f.persistence.load(id).orElseThrow();
        for (var rc : DriverPersistence.Record.class.getRecordComponents()) {
            assertFalse(rc.getType().getName().contains("Plan"), rc.getName());
            assertFalse(rc.getType().getName().contains("Stage"), rc.getName());
        }
        assertEquals(2, DriverPersistence.Record.class.getRecordComponents().length, "record contains only ProductionOrder + receipt refs");
    }
    @Test void failedMachineReplansWithinBoundWithFreshPlanGenerationAndNewRunId() {
        DriverFixture f = new DriverFixture(); f.failAdvanceTimes = 1; String id = "order-replan";
        f.driveToComplete(id);
        assertEquals(OrderState.COMPLETED, f.persisted(id).state()); assertEquals(5, f.persisted(id).confirmedProduced());
        assertEquals(2, f.calls.stream().filter("preview"::equals).count()); assertEquals(2, f.calls.stream().filter("submit"::equals).count());
        assertEquals(2, f.persisted(id).planGeneration());
        assertTrue(f.evidence.stream().anyMatch(s -> s.equals("RTS-EXEC-006:replan_machine_advance_unconfirmed")));
        assertTrue(f.seen.stream().anyMatch(r -> r.runId().startsWith(id + ":0:2:")));
        assertTrue(f.evidence.stream().noneMatch(s -> s.startsWith("RTS-EXEC-016")), "first retry remains inside frozen budget");
        assertEquals(1, f.calls.stream().filter("collect"::equals).count());
    }
    @Test void persistenceFailureRollsBackMemoryAndNextTickRetriesSameTransition() {
        DriverFixture f = new DriverFixture(); String id = "order-persist-fail";
        f.clock++; f.tick(id); assertEquals(OrderState.RUNNING, f.persisted(id).state());
        f.persistence.failSave = true; f.clock++; f.tick(id);
        assertTrue(f.evidence.stream().anyMatch(s -> s.equals("RTS-EXEC-025:persistence_failed")));
        assertTrue(f.seen.isEmpty(), "failed first persist must not dispatch after rollback");
        f.persistence.failSave = false; f.clock++; f.tick(id);
        assertTrue(f.seen.isEmpty(), "PENDING->READY transition is repeated once; no premature dispatch");
        assertEquals(0, f.calls.stream().filter("dispatch"::equals).count());
        f.clock++; f.tick(id); assertEquals(1, f.calls.stream().filter("dispatch"::equals).count());
    }
}
