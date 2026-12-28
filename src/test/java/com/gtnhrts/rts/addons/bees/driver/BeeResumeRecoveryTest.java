package com.gtnhrts.rts.addons.bees.driver;

import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.BeeTestSupport;
import com.gtnhrts.rts.addons.bees.driver.BeeTaskDriverTest.FakeBeeWorld;
import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.addons.bees.driver.data.BeeInspectionStore;
import com.gtnhrts.rts.addons.bees.driver.data.BeeRunCodec;
import com.gtnhrts.rts.addons.bees.driver.data.BeeRunRecord;
import com.gtnhrts.rts.addons.bees.model.BeeDiagnostics;
import com.gtnhrts.rts.addons.bees.model.BeeEvidence;
import com.gtnhrts.rts.addons.bees.model.BeeHiveKind;
import com.gtnhrts.rts.addons.bees.model.BeeHiveModel;
import com.gtnhrts.rts.addons.bees.model.BeeHiveState;
import com.gtnhrts.rts.addons.bees.model.BeeStock;
import com.gtnhrts.rts.addons.bees.model.BeeUnit;
import com.gtnhrts.rts.addons.bees.model.BeeUnitKind;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.world.Confidence;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class BeeResumeRecoveryTest {
    private static BeeStock parents(int copies) {
        List<BeeUnit> units = new java.util.ArrayList<>();
        for (int i = 0; i < copies; i++) {
            units.add(BeeTestSupport.unit(BeeTestSupport.A, BeeUnitKind.PRINCESS, "a-p" + i));
            units.add(BeeTestSupport.unit(BeeTestSupport.B, BeeUnitKind.DRONE, "b-d" + i));
        }
        return BeeStock.of(units, List.of());
    }

    private static BeeRunRecord sampleRecord(String runKey) {
        BeeRunRecord.Check check = new BeeRunRecord.Check("h1", 0, 10, 64, 20, true, BeeHiveKind.APIARY,
                BeeHiveState.EMPTY, BeeHiveInspector.Conclusion.READY_BREED,
                List.of(BeeHiveInspector.Issue.NO_SOURCE, BeeHiveInspector.Issue.LAST_SOURCE), 0, 0, 77L);
        return new BeeRunRecord(BeeRunRecord.CURRENT_SCHEMA, runKey, BeeTaskKinds.Mode.BREED, 2, 1, 0,
                BeeRunState.Phase.WAITING.name(), "", 77L, List.of(check));
    }

    @Test
    void codecRoundTripIsDeterministicAndRejectsCorruptOrNewerSchemas() {
        BeeRunRecord record = sampleRecord("task-1");
        String encoded = BeeRunCodec.encode(record);
        assertEquals(record, BeeRunCodec.decode(encoded));
        assertEquals(encoded, BeeRunCodec.encode(BeeRunCodec.decode(encoded)));
        assertTrue(encoded.startsWith("schemaVersion=1\n"));
        assertFalse(encoded.contains("secret"));
        assertEquals(2, record.checks().get(0).issues().size());
        assertThrows(UnsupportedOperationException.class, () -> record.checks().clear());
        assertThrows(UnsupportedOperationException.class, () -> record.checks().get(0).issues().clear());

        for (String corrupt : List.of("", "bad", "schemaVersion=1\nrunKey=x\n",
                encoded.replace("mode=BREED", "mode=BOGUS"), encoded.replace("updatedAtTick=77", "updatedAtTick=-1"),
                encoded + "unknown=1\n", encoded + "schemaVersion=1\n")) {
            BeeRunCodec.CodecException failure = assertThrows(BeeRunCodec.CodecException.class,
                    () -> BeeRunCodec.decode(corrupt));
            assertEquals(BeeRunCodec.Failure.CORRUPT, failure.failure());
            assertEquals(BeeDriverDiagnostics.RECORD_INVALID, failure.code());
            assertFalse(failure.getMessage().contains("Exception"));
        }
        BeeRunCodec.CodecException newer = assertThrows(BeeRunCodec.CodecException.class,
                () -> BeeRunCodec.decode(encoded.replaceFirst("schemaVersion=1", "schemaVersion=2")));
        assertEquals(BeeRunCodec.Failure.TOO_NEW, newer.failure());
        assertThrows(IllegalArgumentException.class, () -> new BeeRunRecord(2, "task-2", BeeTaskKinds.Mode.CHECK,
                0, 0, 0, "ACTIVE", "", 0L, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new BeeRunRecord(1, "task-2", BeeTaskKinds.Mode.CHECK,
                0, 0, 0, "ACTIVE", "RTS-BEES-999", 0L, List.of()));
    }

    @Test
    void corruptedOrTooNewRecordsAreReadOnlyAndNeverOverwrittenOrDeleted() {
        String scope = "world-0", runKey = "task-40";
        String namespace = "modules/bees/" + scope + "/runs";
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        backing.data.put(namespace + "/" + runKey, "damaged-old-file");
        BeeInspectionStore corrupted = new BeeInspectionStore(backing, scope);
        assertEquals(BeeInspectionStore.LoadStatus.CORRUPT, corrupted.load(runKey).status());
        assertTrue(corrupted.readOnly(runKey));
        BeeRunRecord valid = sampleRecord(runKey);
        assertEquals(BeeInspectionStore.SaveStatus.BLOCKED, corrupted.save(valid));
        assertEquals("damaged-old-file", backing.data.get(namespace + "/" + runKey));

        BeeTestSupport.MemoryBacking newerBacking = new BeeTestSupport.MemoryBacking();
        String encoded = BeeRunCodec.encode(valid);
        String newer = encoded.replaceFirst("schemaVersion=1", "schemaVersion=9");
        newerBacking.data.put(namespace + "/" + runKey, newer);
        BeeInspectionStore tooNew = new BeeInspectionStore(newerBacking, scope);
        assertEquals(BeeInspectionStore.LoadStatus.TOO_NEW, tooNew.load(runKey).status());
        assertEquals(BeeInspectionStore.SaveStatus.BLOCKED, tooNew.save(valid));
        assertEquals(newer, newerBacking.data.get(namespace + "/" + runKey));
        assertFalse(tooNew.load(runKey).messageKey().isEmpty());

        BeeTestSupport.MemoryBacking fresh = new BeeTestSupport.MemoryBacking();
        BeeInspectionStore store = new BeeInspectionStore(fresh, scope);
        assertEquals(BeeInspectionStore.LoadStatus.ABSENT, store.load(runKey).status());
        assertEquals(BeeInspectionStore.SaveStatus.SAVED, store.save(valid));
        assertEquals(valid, new BeeInspectionStore(fresh, scope).load(runKey).record());
        // A second writer that has not observed the new checksum gets conflict, not an overwrite.
        BeeTestSupport.MemoryBacking secondBacking = new BeeTestSupport.MemoryBacking();
        secondBacking.data.put(namespace + "/" + runKey, encoded);
        BeeInspectionStore first = new BeeInspectionStore(secondBacking, scope);
        BeeInspectionStore second = new BeeInspectionStore(secondBacking, scope);
        assertTrue(first.load(runKey).status() == BeeInspectionStore.LoadStatus.OK);
        assertTrue(second.load(runKey).status() == BeeInspectionStore.LoadStatus.OK);
        BeeRunRecord firstUpdate = new BeeRunRecord(BeeRunRecord.CURRENT_SCHEMA, runKey, BeeTaskKinds.Mode.BREED,
                4, 1, 0, BeeRunState.Phase.WAITING.name(), "", 79L, valid.checks());
        assertEquals(BeeInspectionStore.SaveStatus.SAVED, second.save(firstUpdate));
        BeeRunRecord changed = new BeeRunRecord(BeeRunRecord.CURRENT_SCHEMA, runKey, BeeTaskKinds.Mode.BREED,
                3, 1, 0, BeeRunState.Phase.WAITING.name(), "", 78L, valid.checks());
        assertEquals(BeeInspectionStore.SaveStatus.CONFLICT, first.save(changed));
        assertEquals(BeeRunCodec.encode(firstUpdate), secondBacking.data.get(namespace + "/" + runKey));
        fresh.fail = true;
        BeeInspectionStore failing = new BeeInspectionStore(fresh, scope);
        assertEquals(BeeInspectionStore.LoadStatus.FAILED, failing.load("another").status());
    }

    @Test
    void driverRejectsDamagedRecordWith210BeforeWorldReadOrWrite() {
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        String scope = "world-0";
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC", 41L, 0L);
        String namespace = "modules/bees/" + scope + "/runs";
        String key = namespace + "/" + ctx.taskId().canonical();
        backing.data.put(key, "damaged-old-file");
        FakeBeeWorld world = new FakeBeeWorld().stock(parents(2)).hive("h1", BeeTestSupport.emptyHive(BeeTestSupport.POS1));
        BeeTaskDriver driver = new BeeTaskDriver(world, world, new BeeInspectionStore(backing, scope));
        driver.onStart(ctx);
        assertEquals(1, ctx.failures.size());
        assertEquals(BeeDriverDiagnostics.RECORD_INVALID, ctx.failures.get(0).code());
        assertEquals("recordCorrupt", ctx.failures.get(0).args().get("detail"));
        assertEquals(0, world.readCalls);
        assertEquals(0, world.actionCalls);
        assertEquals("damaged-old-file", backing.data.get(key));
        assertEquals(1, backing.data.size());
    }

    @Test
    void pauseStopsWithoutRemovingPlacedBeesResumeOnlyRechecksAndCancelKeepsData() {
        FakeBeeWorld world = new FakeBeeWorld().stock(parents(2)).hive("h1", BeeTestSupport.emptyHive(BeeTestSupport.POS1));
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        BeeTaskDriver driver = new BeeTaskDriver(world, world, new BeeInspectionStore(backing, "world-0"));
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;maxRounds=3;maxWaitTicks=100", 42L, 0L);
        driver.onStart(ctx);
        driver.onTick(ctx);
        driver.onTick(ctx);
        assertEquals(BeeRunState.Phase.WAITING, driver.state().phase());
        assertEquals(2, world.actions.size());
        driver.onPause(ctx);
        assertEquals(BeeRunState.Phase.PAUSED, driver.state().phase());
        int readsAtPause = world.readCalls;
        driver.onTick(ctx);
        assertEquals(2, world.actionCalls);
        assertEquals(readsAtPause, world.readCalls, "paused driver issues no new work on tick");
        assertEquals(2, world.hive("h1").units().size(), "pause never removes already placed bees");

        driver.onResume(ctx);
        assertEquals(BeeRunState.Phase.ACTIVE, driver.state().phase());
        assertEquals(2, world.actionCalls, "onResume only re-reads and never auto-plays an action");
        assertTrue(world.readCalls > readsAtPause);
        assertFalse(driver.state().inspections().isEmpty());
        assertNull(driver.state().pendingPrincess());
        driver.onTick(ctx);
        assertEquals(2, world.actionCalls, "no duplicate placement after resume; hive with bees waits");
        assertEquals(BeeRunState.Phase.WAITING, driver.state().phase());
        assertEquals(2, world.hive("h1").units().size());

        driver.onCancel(ctx);
        assertEquals(BeeRunState.Phase.CANCELLED, driver.state().phase());
        assertEquals(2, world.actionCalls);
        assertEquals(2, world.hive("h1").units().size(), "cancel leaves placed bees in place for manual review");
        driver.onTick(ctx);
        assertEquals(2, world.actionCalls);
        assertFalse(ctx.completed);
        assertTrue(ctx.failures.isEmpty());
        BeeRunRecord saved = BeeRunCodec.decode(backing.data.get("modules/bees/world-0/runs/" + ctx.taskId().canonical()));
        assertEquals(BeeRunState.Phase.CANCELLED.name(), saved.phase());
        assertNotNull(saved.checks().get(0));
    }

    @Test
    void recoverLoadsRecordRechecksOnlyAndWaitsForExplicitResumeBeforeAnyNewAction() {
        String scope = "world-0";
        String runKey = new com.gtnhrts.rts.api.core.TaskId(new UUID(0, 43L)).canonical();
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        BeeInspectionStore seedStore = new BeeInspectionStore(backing, scope);
        BeeRunRecord seed = new BeeRunRecord(BeeRunRecord.CURRENT_SCHEMA, runKey, BeeTaskKinds.Mode.BREED,
                1, 0, 0, BeeRunState.Phase.WAITING.name(), "", 5L, List.of());
        assertEquals(BeeInspectionStore.SaveStatus.SAVED, seedStore.save(seed));
        FakeBeeWorld world = new FakeBeeWorld().stock(parents(2)).hive("h1", BeeTestSupport.emptyHive(BeeTestSupport.POS1));
        BeeTaskDriver driver = new BeeTaskDriver(world, world, new BeeInspectionStore(backing, scope));
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=BREED;hives=HIVES;targetSpecies=forestry:speciesC;maxRounds=3;maxWaitTicks=100", 43L, 10L);
        InstructionId unconfirmed = InstructionId.of(new UUID(9, 1));
        RecoveryReport report = new RecoveryReport(10L, List.of(), List.of(), List.of(unconfirmed), List.of("RTS-BEES-209"));
        driver.onRecover(ctx, report);
        assertTrue(ctx.failures.isEmpty());
        assertFalse(ctx.completed);
        assertTrue(ctx.awaitReasons.isEmpty());
        assertEquals(0, world.actionCalls);
        assertEquals(1, world.readCalls, "recover reads hives but does not replay prior action");
        assertEquals(BeeRunState.Phase.RECOVERED, driver.state().phase());
        assertEquals(BeeDriverDiagnostics.RESUMED_UNCERTAIN, driver.state().lastCode());
        assertEquals(1, driver.state().rounds(), "persisted progress restored, not reset");
        assertEquals(4, world.stock.units().size());

        driver.onTick(ctx);
        assertEquals(0, world.actionCalls, "recovered task waits for explicit RESUME");
        assertEquals(1, world.readCalls);
        driver.onResume(ctx);
        assertEquals(0, world.actionCalls, "onResume rechecks and plans only; action happens on next tick");
        assertEquals(BeeRunState.Phase.ACTIVE, driver.state().phase());
        assertEquals(2, world.readCalls);
        assertTrue(ctx.failures.isEmpty());
        driver.onTick(ctx);
        assertEquals(1, world.actionCalls);
        assertEquals(BeeUnitKind.PRINCESS, world.actions.get(0).unit().kind());
        assertEquals(BeeRunState.Phase.PLACED_PRINCESS, driver.state().phase());
        assertFalse(ctx.progress.isEmpty());
    }

    @Test
    void persistedWaitRoundsAreRestoredSoRelogCannotResetBoundedBudget() {
        String scope = "world-0";
        String runKey = new com.gtnhrts.rts.api.core.TaskId(new UUID(0, 44L)).canonical();
        BeeTestSupport.MemoryBacking backing = new BeeTestSupport.MemoryBacking();
        BeeInspectionStore seedStore = new BeeInspectionStore(backing, scope);
        seedStore.load(runKey);
        SeedRecord.write(seedStore, runKey);
        BeeUnit queen = BeeTestSupport.unit(BeeTestSupport.C, BeeUnitKind.QUEEN, "queen");
        BeeHiveModel waiting = BeeHiveModel.observe(BeeTestSupport.POS1, BeeHiveKind.APIARY, List.of(), queen,
                List.of(), List.of(), List.of(), List.of(), 0L, Confidence.OBSERVED, BeeDiagnostics.SourceStatus.READY);
        FakeBeeWorld world = new FakeBeeWorld().stock(BeeStock.empty()).hive("h1", waiting);
        BeeTaskDriver driver = new BeeTaskDriver(world, world, new BeeInspectionStore(backing, scope));
        BeeTestSupport.FakeTaskContext ctx = BeeTestSupport.context(
                "mode=COLLECT;hives=HIVES;productKey=" + BeeTestSupport.productKey() + ";count=1;maxRounds=2;maxWaitTicks=100",
                44L, 0L);
        driver.onStart(ctx);
        assertTrue(ctx.failures.isEmpty());
        assertEquals(2, driver.state().rounds());
        driver.onTick(ctx);
        assertEquals(BeeDriverDiagnostics.WAIT_EXHAUSTED, ctx.failures.get(0).code());
        assertEquals(0, world.actionCalls);
    }

    private static final class SeedRecord {
        static void write(BeeInspectionStore store, String runKey) {
            assertEquals(BeeInspectionStore.SaveStatus.SAVED, store.save(new BeeRunRecord(BeeRunRecord.CURRENT_SCHEMA,
                    runKey, BeeTaskKinds.Mode.COLLECT, 2, 0, 0, BeeRunState.Phase.WAITING.name(), "", 5L, List.of())));
        }
    }
}
