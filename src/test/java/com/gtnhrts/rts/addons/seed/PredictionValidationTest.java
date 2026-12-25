package com.gtnhrts.rts.addons.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class PredictionValidationTest {

    private static final String IRON = "gt:iron_ore";
    private static final String GOLD = "gt:gold_ore";
    private static final String COPPER = "gt:copper_ore";
    private static final String TIN = "gt:tin_ore";

    private static final ScanScope LEFT = ScanScope.of(0, 0, 0, 7, 64, 15);
    private static final ScanScope RIGHT = ScanScope.of(8, 0, 0, 15, 64, 10);

    @Test
    void validatorClassifiesHitMissPendingAgainstOnlyMeasuredAndCompleteUnionCoverage() {
        List<Deposit> deposits = new ArrayList<>();
        deposits.add(SeedTestSupport.predicted("p-a-hit", IRON, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, "digest-test-model-1.0", ScanScope.of(1, 10, 1, 2, 12, 2)));
        deposits.add(SeedTestSupport.predicted("p-b-miss-inferred", GOLD, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, "digest-test-model-1.0", ScanScope.of(3, 10, 3, 4, 12, 4)));
        deposits.add(SeedTestSupport.predicted("p-c-miss-union", COPPER, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, "digest-test-model-1.0", ScanScope.of(6, 10, 2, 9, 12, 5)));
        deposits.add(SeedTestSupport.predicted("p-d-pending", TIN, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, "digest-test-model-1.0", ScanScope.of(8, 10, 12, 9, 12, 13)));
        deposits.add(SeedTestSupport.predicted("p-other-model", IRON, SeedTestSupport.OTHER_MODEL_ID,
                SeedTestSupport.OTHER_MODEL_VERSION, "digest-other-model-2.0",
                ScanScope.of(10, 10, 2, 11, 12, 4)));

        deposits.add(SeedTestSupport.measured("obs-hit", IRON, 1, 20L, 30L,
                ScanScope.of(1, 11, 1, 1, 11, 1)));
        deposits.add(SeedTestSupport.measured("obs-for-other", IRON, 1, 20L, 30L,
                ScanScope.of(10, 11, 3, 10, 11, 3)));
        deposits.add(SeedTestSupport.measured("obs-iron-unpredicted", IRON, 1, 20L, 30L,
                ScanScope.of(12, 10, 8, 12, 10, 8)));
        deposits.add(SeedTestSupport.measured("obs-outside", IRON, 1, 20L, 30L,
                ScanScope.of(100, 10, 100, 100, 10, 100)));
        deposits.add(SeedTestSupport.inferred("inferred-gold", GOLD, 25L, ScanScope.of(3, 10, 3, 3, 10, 3)));
        deposits.add(SeedTestSupport.depleted("depleted-gold", GOLD, 25L, ScanScope.of(4, 10, 4, 4, 10, 4)));

        List<ScanResult> scans = List.of(SeedTestSupport.completeScan(LEFT, 20L, 3L),
                SeedTestSupport.completeScan(RIGHT, 20L, 3L));
        SurveySnapshot snapshot = SeedTestSupport.snapshot(deposits, scans);
        SurveySnapshot before = snapshot;
        SeedPredictionRequest request = SeedTestSupport.predictionRequest(SeedSessionId.random(),
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION);
        SeedModelRegistry registry = SeedTestSupport.registry(new SeedTestSupport.TestModel(
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION, value -> List.of()));

        PredictionValidationReport report = new PredictionValidator().validate(snapshot, request);
        assertTrue(report.available());
        assertEquals(null, report.code());
        assertEquals(SeedTestSupport.SCOPE_KEY, report.scopeKey());
        assertEquals(0, report.dimension());
        assertEquals(SeedTestSupport.BOX, report.box());
        assertEquals(SeedTestSupport.MODEL_ID, report.modelId());
        assertEquals(30L, report.observedAtTick());
        assertEquals(3L, report.worldRevision());
        Map<String, PredictionValidationReport.Outcome> outcomes = new LinkedHashMap<>();
        for (PredictionValidationReport.PredictionResult result : report.predictions()) {
            outcomes.put(result.predictionId(), result.outcome());
        }
        assertEquals(Map.of(
                "p-a-hit", PredictionValidationReport.Outcome.HIT,
                "p-b-miss-inferred", PredictionValidationReport.Outcome.MISS,
                "p-c-miss-union", PredictionValidationReport.Outcome.MISS,
                "p-d-pending", PredictionValidationReport.Outcome.PENDING), outcomes);
        assertEquals(1, report.hitCount());
        assertEquals(2, report.missCount());
        assertEquals(1, report.pendingCount());
        assertEquals(4, report.totalPredictions());
        assertEquals(0.75d, report.coverage(), 1.0e-9);
        assertFalse(report.isFullyDecided());
        assertEquals(List.of("obs-for-other", "obs-iron-unpredicted"), report.measuredOnly());
        assertEquals(2, report.measuredOnlyCount());
        assertEquals(before, snapshot, "validator never mutates the immutable snapshot");
        assertEquals(1, registry.size());
    }

    @Test
    void partialOrBudgetExhaustedScanNeverCertifiesMiss() {
        ScanScope target = ScanScope.of(2, 10, 2, 3, 11, 3);
        Deposit predicted = SeedTestSupport.predicted("p-needs-scan", GOLD, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, "digest-test-model-1.0", target);
        ScanResult partial = new ScanResult(SeedTestSupport.SCOPE_KEY, 0, SeedTestSupport.BOX, 20L, 3L,
                10, 10, 10, 0, 0, true, false, List.of(), List.of(ScanResult.DIAG_BUDGET_EXHAUSTED));
        SurveySnapshot snapshot = SeedTestSupport.snapshot(List.of(predicted), List.of(partial));
        SeedPredictionRequest request = SeedTestSupport.predictionRequest(SeedSessionId.random(),
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION);
        PredictionValidationReport report = new PredictionValidator().validate(snapshot, request);
        assertEquals(1, report.totalPredictions());
        assertEquals(PredictionValidationReport.Outcome.PENDING, report.predictions().get(0).outcome());
        assertEquals(0, report.missCount());
        assertTrue(report.measuredOnly().isEmpty());

        SurveySnapshot noScan = SeedTestSupport.snapshot(List.of(predicted), List.of());
        PredictionValidationReport pendingOnly = new PredictionValidator().validate(noScan, request);
        assertEquals(PredictionValidationReport.Outcome.PENDING, pendingOnly.predictions().get(0).outcome());
        assertEquals(0.0d, pendingOnly.coverage(), 0.0d);
        assertFalse(pendingOnly.isFullyDecided());
    }

    @Test
    void measuredOnlySeparatesObservedButUnpredictedDepositsAndNoPredictionsIsAllowed() {
        Deposit measured = SeedTestSupport.measured("only-measured", GOLD, 2, 10L, 11L,
                ScanScope.of(1, 10, 1, 1, 10, 1));
        SurveySnapshot snapshot = SeedTestSupport.snapshot(List.of(measured), List.of());
        SeedPredictionRequest request = SeedTestSupport.predictionRequest(SeedSessionId.random(),
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION);
        PredictionValidationReport report = new PredictionValidator().validate(snapshot, request);
        assertTrue(report.available());
        assertTrue(report.predictions().isEmpty());
        assertEquals(List.of("only-measured"), report.measuredOnly());
        assertEquals(0.0d, report.coverage(), 0.0d);
        assertEquals(0, report.hitCount() + report.missCount() + report.pendingCount());
        assertFalse(report.isFullyDecided());
    }

    @Test
    void coverageUnionAlgorithmHandlesExactThreeDimensionalBoundaries() {
        ScanScope target = ScanScope.of(0, 0, 0, 1, 1, 1);
        assertTrue(PredictionValidator.coveredByUnion(target, List.of(target)));
        assertTrue(PredictionValidator.coveredByUnion(target, List.of(
                ScanScope.of(0, 0, 0, 0, 1, 1), ScanScope.of(1, 0, 0, 1, 1, 1))));
        assertTrue(PredictionValidator.coveredByUnion(target, List.of(
                ScanScope.of(0, 0, 0, 1, 1, 0), ScanScope.of(0, 0, 1, 1, 1, 1))));
        assertFalse(PredictionValidator.coveredByUnion(target, List.of(ScanScope.of(0, 0, 0, 1, 1, 0))));
        assertFalse(PredictionValidator.coveredByUnion(target, List.of(
                ScanScope.of(0, 0, 0, 0, 1, 1))));
        assertFalse(PredictionValidator.coveredByUnion(target, List.of()));

        ScanScope wideTarget = ScanScope.of(0, 0, 0, 9, 9, 9);
        List<ScanScope> overlapping = List.of(
                ScanScope.of(0, 0, 0, 5, 9, 9),
                ScanScope.of(4, 0, 0, 9, 9, 4),
                ScanScope.of(4, 0, 5, 9, 9, 9));
        assertTrue(PredictionValidator.coveredByUnion(wideTarget, overlapping));
        assertFalse(PredictionValidator.coveredByUnion(wideTarget, overlapping.subList(0, 2)));
    }

    @Test
    void mismatchedSnapshotScopeOrDimensionIsRejectedAndUnavailableReportHasNoFacts() {
        SurveySnapshot snapshot = SeedTestSupport.snapshot(List.of(), List.of());
        SeedPredictionRequest request = SeedTestSupport.predictionRequest(SeedSessionId.random(),
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION);
        SeedPredictionRequest wrongDimension = new SeedPredictionRequest(request.sessionId(),
                request.scopeKey(), 1, request.box(), request.kinds(), request.modelId(),
                request.modelVersion(), request.maxChunks(), request.maxDeposits());
        assertThrows(IllegalArgumentException.class,
                () -> new PredictionValidator().validate(snapshot, wrongDimension));
        SeedPredictionRequest wrongScope = new SeedPredictionRequest(request.sessionId(), "solo/s_other-00000000",
                0, request.box(), request.kinds(), request.modelId(), request.modelVersion(),
                request.maxChunks(), request.maxDeposits());
        assertThrows(IllegalArgumentException.class,
                () -> new PredictionValidator().validate(snapshot, wrongScope));

        PredictionValidationReport unavailable = PredictionValidationReport.unavailable(
                request.scopeKey(), request.dimension(), request.box(), request.modelId(),
                request.modelVersion(), SeedDiagnostics.CODE_VALIDATION_UNAVAILABLE);
        assertFalse(unavailable.available());
        assertEquals(SeedDiagnostics.CODE_VALIDATION_UNAVAILABLE, unavailable.code());
        assertTrue(unavailable.predictions().isEmpty());
        assertTrue(unavailable.measuredOnly().isEmpty());
        assertEquals(0.0d, unavailable.coverage(), 0.0d);
    }
}
