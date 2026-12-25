package com.gtnhrts.rts.addons.exploration.data;

import static com.gtnhrts.rts.addons.exploration.data.ExplorationFixture.ORE;
import static com.gtnhrts.rts.addons.exploration.data.ExplorationFixture.OTHER_ORE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.OreEvidence;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.world.BlockPos;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.core.scope.ScopePaths;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SurveyStoreImplTest {

    @TempDir
    Path tempDir;

    @Test
    void measuredEvidenceIsPersistedThroughDataStoreVersionedAndReopenable() {
        ExplorationFixture fx = new ExplorationFixture(tempDir);
        Deposit firstSummary = ExplorationFixture.measured("vein-1", ORE, 2, 10, 30);
        OreEvidence first = ExplorationFixture.measuredEvidence("ev-1", "vein-1",
                new BlockPos(1, 11, 1), ORE, 15);
        SurveySnapshot revisionOne = fx.survey.recordMeasured(fx.scope, firstSummary, List.of(first));

        assertEquals(1, revisionOne.revision());
        assertEquals(1, revisionOne.deposits().size());
        assertEquals(EvidenceGrade.MEASURED, revisionOne.deposit("vein-1").orElseThrow().grade());
        assertEquals(List.of(first), revisionOne.evidenceFor("vein-1"));
        assertEquals(30, revisionOne.latestObservedAtTick());
        assertEquals(7, revisionOne.latestWorldRevision());

        Path file = ScopePaths.data(fx.root, SurveyStoreImpl.key(fx.scope, 0), SurveyStoreImpl.kindSpec());
        assertTrue(Files.exists(file));
        String portable = file.toString().replace('\\', '/');
        assertTrue(portable.contains("/modules/exploration/" + fx.scopeKey + "/d0/survey/survey.rtsd"));
        assertEquals(List.of(SurveyStoreImpl.key(fx.scope, 0)),
                fx.store.list(fx.scope, 0, SurveyStoreImpl.KIND));
        assertEquals(revisionOne, fx.reopen().snapshot(fx.scope, 0));

        Deposit updatedSummary = ExplorationFixture.measured("vein-1", ORE, 3, 10, 40);
        OreEvidence second = ExplorationFixture.measuredEvidence("ev-2", "vein-1",
                new BlockPos(2, 12, 2), ORE, 35);
        SurveySnapshot revisionTwo = fx.survey.recordMeasured(fx.scope, updatedSummary, List.of(second));

        assertEquals(2, revisionTwo.revision());
        Deposit stored = revisionTwo.deposit("vein-1").orElseThrow();
        assertEquals(3, stored.samples());
        assertEquals(10, stored.firstSeenTick());
        assertEquals(40, stored.lastSeenTick());
        assertEquals(List.of("ev-1", "ev-2"),
                revisionTwo.evidenceFor("vein-1").stream().map(OreEvidence::id).toList());
        assertEquals(1, fx.store.backups(SurveyStoreImpl.key(fx.scope, 0)).size());
    }

    @Test
    void inferredCannotBeForgedAsMeasuredOrOverwriteMeasured() {
        ExplorationFixture fx = new ExplorationFixture(tempDir);
        Deposit inferred = ExplorationFixture.inferred("inf-1", ORE, 1, 10, 20);
        OreEvidence inferredEvidence = ExplorationFixture.inferredEvidence("inf-ev", "inf-1",
                new BlockPos(1, 11, 1), ORE, 15);
        SurveySnapshot baseline = fx.survey.recordInferred(fx.scope, inferred, List.of(inferredEvidence));
        assertEquals(EvidenceGrade.INFERRED, baseline.deposit("inf-1").orElseThrow().grade());

        assertThrows(IllegalArgumentException.class,
                () -> fx.survey.recordMeasured(fx.scope, ExplorationFixture.measured("inf-1", ORE, 2, 10, 30)));
        assertEquals(baseline, fx.survey.snapshot(fx.scope, 0));
        assertThrows(IllegalArgumentException.class,
                () -> fx.survey.recordInferred(fx.scope, ExplorationFixture.measured("bad-inferred", ORE, 1, 10, 20)));
        assertEquals(baseline, fx.survey.snapshot(fx.scope, 0));

        SurveySnapshot withMeasured = fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("measured-same-place", ORE, 1, 10, 25));
        assertEquals(2, withMeasured.revision());
        assertEquals(2, withMeasured.deposits().size());
        assertEquals(EvidenceGrade.INFERRED, withMeasured.deposit("inf-1").orElseThrow().grade());
        assertEquals(EvidenceGrade.MEASURED,
                withMeasured.deposit("measured-same-place").orElseThrow().grade());
        assertEquals(1, withMeasured.deposits().stream().filter(d -> d.grade().mayTarget()).count());
    }

    @Test
    void predictionBatchIsAtomicAndNeverOverwritesMeasuredInferredOrDepleted() {
        ExplorationFixture fx = new ExplorationFixture(tempDir);
        SurveySnapshot withMeasured = fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("live-1", ORE, 1, 10, 30));
        Deposit first = ExplorationFixture.predicted("guess-1", OTHER_ORE, 20, 25);
        Deposit conflicting = ExplorationFixture.predicted("live-1", OTHER_ORE, 20, 25);

        assertThrows(IllegalArgumentException.class,
                () -> fx.survey.recordPredictedBatch(fx.scope, List.of(first, conflicting)));
        assertEquals(withMeasured, fx.survey.snapshot(fx.scope, 0));
        assertTrue(fx.survey.snapshot(fx.scope, 0).deposit("guess-1").isEmpty());
        assertEquals(EvidenceGrade.MEASURED,
                fx.survey.snapshot(fx.scope, 0).deposit("live-1").orElseThrow().grade());

        assertThrows(IllegalArgumentException.class, () -> fx.survey.recordPredictedBatch(fx.scope, List.of()));
        assertThrows(IllegalArgumentException.class, () -> fx.survey.recordPredictedBatch(fx.scope,
                List.of(first, ExplorationFixture.measured("not-predicted", ORE, 1, 10, 20))));
        assertThrows(IllegalArgumentException.class,
                () -> fx.survey.recordPredictedBatch(fx.scope, List.of(first, first)));
        assertEquals(withMeasured, fx.survey.snapshot(fx.scope, 0));

        Deposit second = ExplorationFixture.predicted("guess-2", OTHER_ORE, 22, 27);
        SurveySnapshot predicted = fx.survey.recordPredictedBatch(fx.scope, List.of(second, first));
        assertEquals(2, predicted.revision());
        assertEquals(3, predicted.deposits().size());
        assertEquals(EvidenceGrade.MEASURED, predicted.deposit("live-1").orElseThrow().grade());
        assertEquals(EvidenceGrade.PREDICTED, predicted.deposit("guess-1").orElseThrow().grade());
        assertEquals(EvidenceGrade.PREDICTED, predicted.deposit("guess-2").orElseThrow().grade());
        assertEquals("test-model", predicted.deposit("guess-1").orElseThrow().modelId());
        assertEquals(1, predicted.deposits().stream().filter(d -> d.grade().mayTarget()).count());
        assertEquals(List.of(), predicted.evidence());
        assertEquals(predicted, fx.survey.recordPredictedBatch(fx.scope, List.of(first, second)));
    }

    @Test
    void depletionNeedsFreshConfirmedRecheckAndCanBeReopenedByNewerObservation() {
        ExplorationFixture fx = new ExplorationFixture(tempDir);
        SurveySnapshot baseline = fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("deposit-1", ORE, 1, 10, 100));
        BlockPos inside = new BlockPos(1, 11, 1);

        OreEvidence notDepletionGrade = ExplorationFixture.measuredEvidence("bad-grade", "deposit-1",
                inside, ORE, 110);
        assertThrows(IllegalArgumentException.class, () -> fx.survey.markDepleted(fx.scope, 0,
                "deposit-1", "gone", 110, notDepletionGrade));
        OreEvidence outside = ExplorationFixture.depletionEvidence("bad-position", "deposit-1",
                new BlockPos(50, 11, 1), ORE, 110);
        assertThrows(IllegalArgumentException.class, () -> fx.survey.markDepleted(fx.scope, 0,
                "deposit-1", "gone", 110, outside));
        OreEvidence stillSampled = new OreEvidence("still-present", "deposit-1", 0, inside, ORE,
                EvidenceGrade.DEPLETED, Confidence.CONFIRMED, 1, 110, 8L, "player-recheck", null);
        assertThrows(IllegalArgumentException.class, () -> fx.survey.markDepleted(fx.scope, 0,
                "deposit-1", "gone", 110, stillSampled));
        OreEvidence wrongTick = ExplorationFixture.depletionEvidence("wrong-tick", "deposit-1", inside, ORE, 111);
        assertThrows(IllegalArgumentException.class, () -> fx.survey.markDepleted(fx.scope, 0,
                "deposit-1", "gone", 110, wrongTick));
        assertEquals(baseline, fx.survey.snapshot(fx.scope, 0));

        OreEvidence fresh = ExplorationFixture.depletionEvidence("recheck-1", "deposit-1", inside, ORE, 110);
        SurveySnapshot depleted = fx.survey.markDepleted(fx.scope, 0, "deposit-1",
                "fresh recheck observed no ore", 110, fresh);
        assertEquals(2, depleted.revision());
        Deposit marked = depleted.deposit("deposit-1").orElseThrow();
        assertEquals(EvidenceGrade.DEPLETED, marked.grade());
        assertEquals(110, marked.lastSeenTick());
        assertEquals("fresh recheck observed no ore", marked.depletionReason());
        assertFalse(marked.grade().mayTarget());
        assertTrue(depleted.evidenceFor("deposit-1").contains(fresh));
        assertEquals(depleted, fx.survey.markDepleted(fx.scope, 0, "deposit-1",
                "fresh recheck observed no ore", 110, fresh));
        assertTrue(fx.survey.needsRecheck(fx.scope, 0, 139, 30).isEmpty());
        assertEquals(List.of("deposit-1"), fx.survey.needsRecheck(fx.scope, 0, 140, 30));

        assertThrows(IllegalArgumentException.class, () -> fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("deposit-1", ORE, 1, 10, 110)));
        assertEquals(depleted, fx.survey.snapshot(fx.scope, 0));
        OreEvidence restoredEvidence = ExplorationFixture.measuredEvidence("restored-1", "deposit-1",
                new BlockPos(2, 12, 2), ORE, 120);
        SurveySnapshot restored = fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("deposit-1", ORE, 2, 10, 120), List.of(restoredEvidence));
        assertEquals(3, restored.revision());
        Deposit liveAgain = restored.deposit("deposit-1").orElseThrow();
        assertEquals(EvidenceGrade.MEASURED, liveAgain.grade());
        assertNull(liveAgain.depletionReason());
        assertEquals(120, liveAgain.lastSeenTick());
        assertEquals(2, liveAgain.samples());
        assertTrue(fx.survey.needsRecheck(fx.scope, 0, 500, 30).isEmpty());
        assertTrue(restored.evidenceFor("deposit-1").stream().anyMatch(item -> item.equals(restoredEvidence)));
    }

    @Test
    void scanCoverageAndMeasuredHitsArePersistedButPartialResultsNeverClaimCompletion() {
        ExplorationFixture fx = new ExplorationFixture(tempDir);
        OreEvidence hit = ExplorationFixture.measuredEvidence("scan:hit-1", null,
                new BlockPos(1, 11, 1), ORE, 25);
        ScanResult complete = new ScanResult(fx.scopeKey, 0, ExplorationFixture.VEIN_BOX, 25, 4,
                64, 64, 64, 0, 0, false, true, List.of(hit), List.of());

        SurveySnapshot revisionOne = fx.survey.recordScan(fx.scope, complete);
        assertEquals(1, revisionOne.revision());
        assertEquals(List.of(complete), revisionOne.scans());
        assertEquals(List.of(hit), revisionOne.evidence());
        assertTrue(revisionOne.isFullyScanned(ExplorationFixture.VEIN_BOX));
        assertNull(revisionOne.evidence().get(0).depositId());
        assertTrue(revisionOne.deposits().isEmpty());
        assertEquals(revisionOne, fx.survey.recordScan(fx.scope, complete));
        assertEquals(revisionOne, fx.reopen().snapshot(fx.scope, 0));

        OreEvidence lateHit = ExplorationFixture.measuredEvidence("scan:hit-2", null,
                new BlockPos(2, 12, 2), ORE, 35);
        ScanResult partial = new ScanResult(fx.scopeKey, 0, ExplorationFixture.VEIN_BOX, 35, 5,
                16, 16, 16, 0, 0, true, false, List.of(lateHit),
                List.of(ScanResult.DIAG_BUDGET_EXHAUSTED));
        SurveySnapshot revisionTwo = fx.survey.recordScan(fx.scope, partial);
        assertEquals(2, revisionTwo.revision());
        assertEquals(2, revisionTwo.scans().size());
        assertEquals(List.of(complete), revisionTwo.scans().stream().filter(ScanResult::complete).toList());
        assertEquals(List.of(ExplorationFixture.VEIN_BOX), revisionTwo.completeScanAreas());
        assertTrue(revisionTwo.isFullyScanned(ScanScope.at(new BlockPos(1, 11, 1))));
        assertTrue(revisionTwo.evidence().stream().anyMatch(item -> item.equals(lateHit)));
        assertTrue(revisionTwo.scans().stream().anyMatch(scan -> scan.diagnostics()
                .contains(ScanResult.DIAG_BUDGET_EXHAUSTED) && !scan.complete()));
    }

    @Test
    void snapshotsAreIsolatedByScopeDimensionAndBox() {
        ExplorationFixture fx = new ExplorationFixture(tempDir);
        SurveySnapshot dimZero = fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("same-id", ORE, 1, 10, 20));
        Deposit dimOneDeposit = new Deposit("same-id", DepositKind.VEIN, 1, ExplorationFixture.VEIN_BOX,
                ORE, null, EvidenceGrade.MEASURED, 1, 10, 20, "world-snapshot", null, null,
                null, null, null, null);
        OreEvidence dimOneEvidence = ExplorationFixture.measuredEvidence(1, "dim1-ev", "same-id",
                new BlockPos(1, 11, 1), ORE, 15);
        SurveySnapshot dimOne = fx.survey.recordMeasured(fx.scope, dimOneDeposit, List.of(dimOneEvidence));
        SurveySnapshot otherScope = fx.survey.recordMeasured(fx.otherScope,
                ExplorationFixture.measured("same-id", OTHER_ORE, 1, 10, 20));

        assertEquals(dimZero, fx.survey.snapshot(fx.scope, 0));
        assertEquals(dimOne, fx.survey.snapshot(fx.scope, 1));
        assertEquals(otherScope, fx.survey.snapshot(fx.otherScope, 0));
        assertEquals(ORE, fx.survey.snapshot(fx.scope, 0).deposit("same-id").orElseThrow().primaryKey());
        assertEquals(OTHER_ORE, fx.survey.snapshot(fx.otherScope, 0).deposit("same-id").orElseThrow().primaryKey());
        assertEquals(1, fx.survey.snapshot(fx.scope, 1).evidence().size());
        assertTrue(fx.survey.snapshot(fx.scope, 0).evidence().isEmpty());

        SurveySnapshot disjoint = fx.survey.snapshot(fx.scope, 0, ScanScope.at(new BlockPos(500, 500, 500)));
        assertTrue(disjoint.deposits().isEmpty());
        assertTrue(disjoint.evidence().isEmpty());
        assertEquals(1, disjoint.revision());
        assertEquals(1, fx.survey.snapshot(fx.scope, 0,
                ScanScope.of(0, 10, 0, 0, 10, 0)).deposits().size());
        assertThrows(IllegalArgumentException.class,
                () -> fx.survey.recordMeasured(ScopeId.global(), ExplorationFixture.measured("g", ORE, 1, 1, 2)));
        assertThrows(IllegalArgumentException.class, () -> fx.survey.snapshot(
                ScopeId.solo("x").player(java.util.UUID.randomUUID()), 0));
    }

    @Test
    void corruptFileIsQuarantinedNotOverwrittenAndFurtherWritesAreBlocked() throws Exception {
        ExplorationFixture fx = new ExplorationFixture(tempDir);
        SurveySnapshot baseline = fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("vein-1", ORE, 1, 10, 30));
        Path file = ScopePaths.data(fx.root, SurveyStoreImpl.key(fx.scope, 0), SurveyStoreImpl.kindSpec());
        String original = Files.readString(file, StandardCharsets.UTF_8);
        String corrupt = original.replace("\"revision\":1", "\"revision\":2");
        assertNotEquals(original, corrupt);
        Files.writeString(file, corrupt, StandardCharsets.UTF_8);

        assertThrows(DataStoreException.class, () -> fx.survey.snapshot(fx.scope, 0));
        assertEquals(corrupt, Files.readString(file, StandardCharsets.UTF_8));
        assertThrows(DataStoreException.class, () -> fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("new", ORE, 1, 10, 20)));
        assertEquals(corrupt, Files.readString(file, StandardCharsets.UTF_8));
        assertEquals(1, baseline.revision());
        assertTrue(Files.exists(fx.root.directory().resolve("quarantine")));
    }

    @Test
    void updatesRejectStaleSamplesMismatchedEvidenceAndIdConflictsWithoutWriting() {
        ExplorationFixture fx = new ExplorationFixture(tempDir);
        OreEvidence first = ExplorationFixture.measuredEvidence("ev-1", "vein-1",
                new BlockPos(1, 11, 1), ORE, 20);
        fx.survey.recordMeasured(fx.scope, ExplorationFixture.measured("vein-1", ORE, 1, 10, 30),
                List.of(first));
        SurveySnapshot baseline = fx.survey.snapshot(fx.scope, 0);

        assertThrows(IllegalArgumentException.class, () -> fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("vein-1", ORE, 2, 10, 29)));
        assertThrows(IllegalArgumentException.class, () -> fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("vein-1", ORE, 2, 10, 40),
                List.of(ExplorationFixture.measuredEvidence("wrong-key", "vein-1",
                        new BlockPos(1, 11, 1), OTHER_ORE, 35))));
        assertThrows(IllegalArgumentException.class, () -> fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("vein-1", ORE, 2, 10, 40),
                List.of(ExplorationFixture.measuredEvidence("outside", "vein-1",
                        new BlockPos(50, 11, 1), ORE, 35))));
        assertThrows(IllegalArgumentException.class, () -> fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("too-many-samples", ORE, 1, 10, 20),
                List.of(ExplorationFixture.measuredEvidence("extra", "too-many-samples",
                        new BlockPos(1, 11, 1), ORE, 15),
                        ExplorationFixture.measuredEvidence("extra-2", "too-many-samples",
                        new BlockPos(2, 11, 1), ORE, 16))));
        assertEquals(baseline, fx.survey.snapshot(fx.scope, 0));

        OreEvidence second = ExplorationFixture.measuredEvidence("ev-2", "vein-1",
                new BlockPos(2, 12, 2), ORE, 35);
        SurveySnapshot updated = fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("vein-1", ORE, 2, 10, 40), List.of(second));
        assertEquals(2, updated.revision());
        assertEquals(2, updated.deposit("vein-1").orElseThrow().samples());
        assertEquals(40, updated.deposit("vein-1").orElseThrow().lastSeenTick());
        assertEquals(2, updated.evidence().size());

        OreEvidence conflictingDuplicate = ExplorationFixture.measuredEvidence("ev-1", "vein-1",
                new BlockPos(1, 11, 1), ORE, 36);
        assertThrows(IllegalArgumentException.class, () -> fx.survey.recordMeasured(fx.scope,
                ExplorationFixture.measured("vein-1", ORE, 3, 10, 50), List.of(conflictingDuplicate)));
        assertEquals(updated, fx.survey.snapshot(fx.scope, 0));
    }

    @Test
    void oilFieldReadingsAndUnsupportedCoordinatesRemainExplicit() {
        ExplorationFixture fx = new ExplorationFixture(tempDir);
        Deposit oil = new Deposit("oil-1", DepositKind.OIL_FIELD, 0, ExplorationFixture.VEIN_BOX, null,
                "fluid:oil", EvidenceGrade.MEASURED, 2, 10, 30, "fluid-sample", 123.5, 4.5,
                null, null, null, null);
        SurveySnapshot measuredOil = fx.survey.recordMeasured(fx.scope, oil);
        Deposit stored = measuredOil.deposit("oil-1").orElseThrow();
        assertEquals("fluid:oil", stored.fluidKey());
        assertEquals(123.5, stored.pressureKpa());
        assertEquals(4.5, stored.yieldMbPerTick());
        assertEquals(EvidenceGrade.MEASURED, stored.grade());

        OreEvidence recheck = new OreEvidence("oil-recheck", "oil-1", 0, new BlockPos(1, 11, 1),
                "fluid:oil", EvidenceGrade.DEPLETED, Confidence.CONFIRMED, 0, 40, 9L, "field-recheck", null);
        SurveySnapshot depleted = fx.survey.markDepleted(fx.scope, 0, "oil-1", "field pressure gone", 40, recheck);
        assertEquals(EvidenceGrade.DEPLETED, depleted.deposit("oil-1").orElseThrow().grade());
        assertEquals(123.5, depleted.deposit("oil-1").orElseThrow().pressureKpa());
        assertEquals(4.5, depleted.deposit("oil-1").orElseThrow().yieldMbPerTick());
    }
}
