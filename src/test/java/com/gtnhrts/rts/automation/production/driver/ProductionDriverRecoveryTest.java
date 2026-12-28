package com.gtnhrts.rts.automation.production.driver;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.store.*;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.automation.production.queue.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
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
        int cancelledDispatches = (int) f.calls.stream().filter("dispatch"::equals).count();
        int cancelledAdvances = (int) f.calls.stream().filter(s -> s.startsWith("advance:")).count();
        f.clock++; f.tick(id);
        for (int i = 0; i < 20; i++) { f.clock++; f.tick(id); }
        assertEquals(cancelledDispatches, f.calls.stream().filter("dispatch"::equals).count(), "cancel never dispatches new work");
        assertEquals(cancelledAdvances, f.calls.stream().filter(s -> s.startsWith("advance:")).count(), "cancel only uses host finishSafely, never normal advance/replay");
        assertEquals(0, f.lifecycleCalls.stream().filter(s -> s.startsWith("progress") || s.startsWith("completed")).count());
        assertNotEquals(OrderState.COMPLETED, f.persisted(id).state(), "cancel/emergency never completes an order");

        DriverFixture g = new DriverFixture(); String gid = "order-estop";
        tickUntil(g, gid, g.driver, "advance:WAIT"); int gCalls = g.calls.size();
        g.driver.emergencyStop(gid); assertEquals(OrderState.NEEDS_ATTENTION, g.persisted(gid).state());
        g.driver.resume(gid); assertEquals(OrderState.NEEDS_ATTENTION, g.persisted(gid).state(), "resume cannot bypass attention gate");
        int gDispatches = (int) g.calls.stream().filter("dispatch"::equals).count();
        int gAdvances = (int) g.calls.stream().filter(s -> s.startsWith("advance:")).count();
        for (int i = 0; i < 20; i++) { g.clock++; g.tick(gid); }
        assertEquals(gDispatches, g.calls.stream().filter("dispatch"::equals).count());
        assertEquals(gAdvances, g.calls.stream().filter(s -> s.startsWith("advance:")).count());
        assertEquals(0, g.lifecycleCalls.stream().filter(s -> s.startsWith("progress") || s.startsWith("completed")).count());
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
        assertEquals(1, f.calls.stream().filter("dispatch"::equals).count(), "PENDING->READY is persisted again, then dispatch is allowed");
        int advanced = f.seen.size(); f.clock++; f.tick(id); assertTrue(f.seen.size() > advanced, "next tick advances the freshly dispatched run normally");
    }
    @Test void realP009StoreSavesReloadsReceiptRefsAndEnforcesCurrentChecksumCas() throws Exception {
        Path temp = Files.createTempDirectory("rts-p073-");
        try {
            List<com.gtnhrts.rts.api.diag.DiagnosticEvent> diagnostics = new ArrayList<>();
            DataStoreImpl data = new DataStoreImpl(DataRoot.of(temp), new KindRegistry(), new NioStoreFileOps(),
                    java.time.Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC), diagnostics::add, "p073");
            ScopeId scope = ScopeId.solo("p073-real");
            com.gtnhrts.rts.api.resource.ItemKey stone = com.gtnhrts.rts.api.resource.ItemKey.of("minecraft:stone", 0, "");
            ProductionOrder initial = new ProductionOrder("order-p009", "task-1", "entry-1", scope, stone.canonical(), 5, 2,
                    OrderState.PAUSED, 1, "baseline-1", 10L);
            DriverPersistence.ReceiptRef ref = new DriverPersistence.ReceiptRef("r-1", ReceiptKind.COLLECT, stone.canonical(),
                    5, 2, ReceiptStatus.PARTIAL, 77L);
            DriverPersistence.P009Store first = new DriverPersistence.P009Store(data, scope);
            first.save(new DriverPersistence.Record(initial, List.of(ref)));
            ProductionOrder updated = new ProductionOrder("order-p009", "task-1", "entry-1", scope, stone.canonical(), 5, 3,
                    OrderState.RUNNING, 2, "baseline-1", 10L);
            first.save(new DriverPersistence.Record(updated, List.of(ref)));
            DriverPersistence.Record reloaded = new DriverPersistence.P009Store(data, scope).load("order-p009").orElseThrow();
            assertEquals(3, reloaded.order().confirmedProduced()); assertEquals(OrderState.RUNNING, reloaded.order().state());
            assertEquals(2, reloaded.order().planGeneration()); assertEquals(1, reloaded.receipts().size());
            assertEquals(ReceiptStatus.PARTIAL, reloaded.receipts().get(0).status()); assertEquals(77L, reloaded.receipts().get(0).observedTick());
            DriverPersistence.Record raw = reloaded;
            assertTrue(first.load("order-p009").isPresent());
            DriverPersistence.P009Store stale = new DriverPersistence.P009Store(data, scope);
            assertEquals(3, stale.load("order-p009").orElseThrow().order().confirmedProduced());
            ProductionOrder another = new ProductionOrder("order-p009", "task-1", "entry-1", scope, stone.canonical(), 5, 4,
                    OrderState.RUNNING, 2, "baseline-1", 10L);
            first.save(new DriverPersistence.Record(another, raw.receipts()));
            DriverPersistence.Failure conflict = assertThrows(DriverPersistence.Failure.class,
                    () -> stale.save(new DriverPersistence.Record(updated, raw.receipts())), "reloaded checksum is stale after first writer saved");
            assertFalse(conflict.code.isBlank());
            assertEquals(4, new DriverPersistence.P009Store(data, scope).load("order-p009").orElseThrow().order().confirmedProduced());
            assertEquals(2, DriverPersistence.Record.class.getRecordComponents().length);
        } finally {
            try (var walk = Files.walk(temp)) { walk.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } }); }
        }
    }
    @Test void realP009InjectedDriverRestartRecoversFreshGenerationAndPreservesConfirmedReceiptOnce() throws Exception {
        Path temp = Files.createTempDirectory("rts-p073-driver-p009-");
        try {
            java.time.Clock fixed = java.time.Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
            ScopeId scope = ScopeId.solo("p073-driver");
            DataStoreImpl data = new DataStoreImpl(DataRoot.of(temp), new KindRegistry(), new NioStoreFileOps(), fixed,
                    event -> { }, "p073-driver");
            DriverPersistence.P009Store store = new DriverPersistence.P009Store(data, scope);
            DriverFixture f = new DriverFixture(store); String id = "order-p009-restart";
            f.stage = new PlanStage(0, "stage-0", new com.gtnhrts.rts.api.recipe.RecipeId("minecraft:stone"), 2,
                    Map.of(DriverFixture.STONE, 4), Map.of(DriverFixture.STONE, 5), Map.of(), List.of(), 0,
                    Optional.empty(), Set.of(), Set.of());
            f.batchQuantum = 1; f.machineSlotCapacity = 1; f.rotatingStations = false; f.scaledReceipts = true;
            DriverPersistence.Record old = null;
            for (int i = 0; i < 30; i++) {
                f.clock++; f.driver.tick(id);
                Optional<DriverPersistence.Record> current = store.load(id);
                if (current.isPresent() && current.get().order().confirmedProduced() > 0) { old = current.get(); break; }
            }
            assertNotNull(old, "first driver persisted confirmed partial progress");
            assertEquals(1, old.order().confirmedProduced());
            String oldReceipt = old.receipts().get(0).receiptId();
            int oldCalls = f.calls.size();
            DataStoreImpl reopened = new DataStoreImpl(DataRoot.of(temp), new KindRegistry(), new NioStoreFileOps(), fixed,
                    event -> { }, "p073-driver");
            DriverPersistence.P009Store reloadedStore = new DriverPersistence.P009Store(reopened, scope);
            DriverFixture g = new DriverFixture(reloadedStore); String gid = id;
            g.planSeq = old.order().planGeneration();
            g.clock++; g.driver.tick(gid);
            assertTrue(g.evidence.stream().anyMatch(s -> s.equals("RTS-EXEC-027:restart_requires_latest_replan")), g.evidence.toString());
            assertEquals(1, g.calls.stream().filter("submit"::equals).count(), "one fresh PlanService generation after real disk reload");
            assertEquals(OrderState.RUNNING, g.persisted(gid).state());
            assertEquals(2, g.persisted(gid).planGeneration());
            assertEquals(1, g.persisted(gid).confirmedProduced(), "stored confirmed retained, not re-counted from old Plan");
            for (int i = 0; i < 60 && g.persisted(gid).state() != OrderState.COMPLETED
                    && g.persisted(gid).state() != OrderState.NEEDS_ATTENTION; i++) { g.clock++; g.driver.tick(gid); }
            assertEquals(OrderState.COMPLETED, g.persisted(gid).state(), g.evidence.toString());
            DriverPersistence.Record done = reloadedStore.load(gid).orElseThrow();
            assertEquals(5, done.order().confirmedProduced());
            assertEquals(2, done.receipts().size(), "old confirmed receipt plus one fresh confirmed receipt");
            assertEquals(2, done.receipts().stream().map(DriverPersistence.ReceiptRef::receiptId).distinct().count());
            assertTrue(done.receipts().stream().anyMatch(r -> r.receiptId().equals(oldReceipt)));
            assertTrue(g.seen.stream().filter(r -> r.phase() == MachinePhase.PREPARE).allMatch(r -> r.runId().contains(":0:2:")),
                    "restart never re-advances old generation machine run");
            assertEquals(oldCalls, f.calls.size(), "old driver instance performed no further actions");
        } finally {
            try (var walk = Files.walk(temp)) { walk.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } }); }
        }
    }
    @Test void realP009CorruptFileDriverFailsClosedWithoutCreatingOrOverwritingOrder() throws Exception {
        Path temp = Files.createTempDirectory("rts-p073-driver-corrupt-");
        try {
            java.time.Clock fixed = java.time.Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
            ScopeId scope = ScopeId.solo("p073-corrupt");
            DataStoreImpl data = new DataStoreImpl(DataRoot.of(temp), new KindRegistry(), new NioStoreFileOps(), fixed,
                    event -> { }, "p073-corrupt");
            DriverPersistence.P009Store store = new DriverPersistence.P009Store(data, scope);
            DriverFixture f = new DriverFixture(store); String id = "order-p009-corrupt";
            f.clock++; f.driver.tick(id);
            assertTrue(store.load(id).isPresent());
            Path file = null;
            try (var walk = Files.walk(temp)) { file = walk.filter(p -> p.toString().endsWith(".rtsd")).findFirst().orElseThrow(); }
            Files.writeString(file, "corrupted-not-a-valid-store-file");
            DataStoreImpl reopened = new DataStoreImpl(DataRoot.of(temp), new KindRegistry(), new NioStoreFileOps(), fixed,
                    event -> { }, "p073-corrupt");
            DriverFixture g = new DriverFixture(new DriverPersistence.P009Store(reopened, scope));
            g.clock++; g.driver.tick(id);
            assertTrue(g.evidence.stream().anyMatch(s -> s.contains("RTS-EXEC-025") && s.contains("persistence_load_rejected")),
                    g.evidence.toString());
            assertTrue(g.calls.stream().noneMatch(s -> s.equals("preview") || s.equals("submit") || s.equals("dispatch")));
            assertTrue(g.seen.isEmpty());
        } finally {
            try (var walk = Files.walk(temp)) { walk.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } }); }
        }
    }
    @Test void realP065AdapterCallbacksBindExecuteProgressOnceAndCompleteEntryWithoutDriverQueueEdits() throws Exception {
        Path temp = Files.createTempDirectory("rts-p073-p065-");
        try {
            java.time.Clock fixed = java.time.Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
            DataStoreImpl data = new DataStoreImpl(DataRoot.of(temp), new KindRegistry(), new NioStoreFileOps(), fixed,
                    event -> { }, "p073-p065");
            QueueScopeRegistry registry = new QueueScopeRegistry();
            QueueEventPublisher publisher = new QueueEventPublisher();
            QueueServiceAdapter adapter = new QueueServiceAdapter(new QueueStore(data), registry, publisher);
            ScopeId queueScope = ScopeId.solo("solo");
            adapter.setRunning(queueScope, true);
            QueueEntry entry = adapter.enqueue(queueScope, DriverFixture.STONE.canonical(), 5, false, Map.of(), false,
                    CancelToken.none());
            assertNotNull(entry);
            adapter.startEntry(queueScope, entry.entryId());
            DriverWiring.LifecycleBridge bridge = DriverWiring.fromQueueCallbacks(new QueueDriverCallbacks(adapter));
            DriverFixture f = new DriverFixture(null, bridge);
            f.entryId = entry.entryId();
            String id = "order-p065-lifecycle";
            f.driveToComplete(id);
            assertEquals(OrderState.COMPLETED, f.persisted(id).state(), f.evidence.toString());
            QueueEntry done = adapter.snapshot(queueScope).entries().stream()
                    .filter(e -> e.entryId().equals(entry.entryId())).findFirst().orElseThrow();
            assertEquals(QueueEntryState.COMPLETED, done.state());
            assertTrue(f.calls.stream().filter("submit"::equals).count() == 1, "driver never edits/restarts queue or resubmits old plan");
            assertEquals(OrderState.COMPLETED, adapter.snapshot(queueScope).entries().stream()
                    .filter(e -> e.entryId().equals(entry.entryId())).findFirst().orElseThrow().state() == QueueEntryState.COMPLETED
                    ? OrderState.COMPLETED : OrderState.FAILED);
        } finally {
            try (var walk = Files.walk(temp)) { walk.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } }); }
        }
    }
}
