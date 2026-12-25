package com.gtnhrts.rts.addons.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.ScanResult;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.exploration.SurveySnapshot;
import com.gtnhrts.rts.api.module.ModuleSide;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import com.gtnhrts.rts.addons.exploration.data.SurveyStoreImpl;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Real DataStore/P117 adapter checks under r2Test (Option B); no Minecraft client is launched. */
final class SeedSurveyAdapterTest {

    private static final String IRON = "gt:iron_ore";
    private static final String COPPER = "gt:copper_ore";
    private static final String TIN = "gt:tin_ore";
    private static final String GOLD = "gt:gold_ore";
    private static final ScanScope IRON_BOUNDS = ScanScope.of(1, 10, 1, 4, 12, 3);
    private static final ScanScope COPPER_BOUNDS = ScanScope.of(2, 10, 5, 4, 12, 6);
    private static final ScanScope TIN_BOUNDS = ScanScope.of(5, 10, 5, 6, 12, 6);
    private static final ScanScope GOLD_BOUNDS = ScanScope.of(10, 10, 5, 11, 12, 6);
    private static final ScanScope LEFT = ScanScope.of(0, 0, 0, 7, 64, 15);
    private static final String DIGEST = "digest-" + SeedTestSupport.MODEL_ID + "-" + SeedTestSupport.MODEL_VERSION;

    private static final LongFunction<List<SeedModel.Prediction>> GENERATOR = seedValue -> {
        if (seedValue == 42L) {
            return List.of(
                    SeedTestSupport.vein(1, 10, 1, 4, 12, 3, IRON),
                    SeedTestSupport.vein(2, 10, 5, 4, 12, 6, COPPER),
                    SeedTestSupport.vein(5, 10, 5, 6, 12, 6, TIN),
                    SeedTestSupport.vein(10, 10, 5, 11, 12, 6, GOLD));
        }
        if (seedValue == 103L || seedValue == 104L) {
            return List.of(
                    SeedTestSupport.vein(1, 10, 1, 4, 12, 3, IRON),
                    SeedTestSupport.vein(10, 10, 5, 11, 12, 6, GOLD));
        }
        return List.of();
    };

    @TempDir
    Path tempDir;
    private DataRoot root;
    private DataStoreImpl dataStore;
    private SurveyStoreImpl survey;
    private final List<DiagnosticEvent> p117Diagnostics = new ArrayList<>();

    @BeforeEach
    void setUp() {
        root = DataRoot.of(tempDir);
        KindRegistry kinds = new KindRegistry();
        SurveyStoreImpl.registerKind(kinds);
        dataStore = new DataStoreImpl(root, kinds, new NioStoreFileOps(),
                Clock.fixed(Instant.parse("2026-12-25T02:00:00Z"), ZoneOffset.UTC),
                p117Diagnostics::add, "seed-adapter-test");
        survey = new SurveyStoreImpl(dataStore);
    }

    private SurveyStoreImpl reopenSurvey() {
        KindRegistry kinds = new KindRegistry();
        SurveyStoreImpl.registerKind(kinds);
        DataStoreImpl reopened = new DataStoreImpl(root, kinds, new NioStoreFileOps(),
                Clock.fixed(Instant.parse("2026-12-25T02:00:00Z"), ZoneOffset.UTC),
                p117Diagnostics::add, "seed-adapter-reopen");
        return new SurveyStoreImpl(reopened);
    }

    @Test
    void predictionIsAtomicPredictedOnlyCoexistsWithMeasuredAndSurvivesReopen() {
        Deposit measured = SeedTestSupport.measured("measured-1", IRON, 2, 20L, 30L, IRON_BOUNDS);
        Deposit inferred = SeedTestSupport.inferred("inferred-1", COPPER, 25L, COPPER_BOUNDS);
        survey.recordMeasured(SeedTestSupport.SCOPE, measured);
        survey.recordInferred(SeedTestSupport.SCOPE, inferred);
        SurveySnapshot beforePredict = survey.snapshot(SeedTestSupport.SCOPE, 0);

        SeedTestSupport.TestModel model = new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, GENERATOR);
        SeedModelRegistry registry = SeedTestSupport.registry(model);
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedToolService service = new SeedToolService(registry, survey, new SeedDiagnostics(sink));
        assertTrue(service.open("42", SeedTestSupport.SCOPE, 0));
        SeedSessionId id = service.sessionId().orElseThrow();
        SeedPredictionRequest request = SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION);
        SeedPredictionBatch batch = service.predict(request).orElseThrow();
        assertEquals(4, batch.records().size());
        SurveySnapshot afterPredict = survey.snapshot(SeedTestSupport.SCOPE, 0);
        assertEquals(beforePredict.revision() + 1L, afterPredict.revision());
        assertTrue(afterPredict.scans().isEmpty());
        assertTrue(afterPredict.deposit("measured-1").isPresent());
        assertEquals(EvidenceGrade.MEASURED, afterPredict.deposit("measured-1").orElseThrow().grade());
        assertEquals(IRON, afterPredict.deposit("measured-1").orElseThrow().primaryKey());
        assertEquals(EvidenceGrade.INFERRED, afterPredict.deposit("inferred-1").orElseThrow().grade());
        assertEquals(6, afterPredict.deposits().size(), "2 observed + 4 predicted, none merged");
        for (Deposit record : batch.records()) {
            assertTrue(afterPredict.deposit(record.id()).isPresent());
            assertEquals(EvidenceGrade.PREDICTED, afterPredict.deposit(record.id()).orElseThrow().grade());
            assertFalse(record.grade().mayTarget());
            assertEquals(record.modelId(), afterPredict.deposit(record.id()).orElseThrow().modelId());
        }
        assertEquals(1, registry.size());
        assertTrue(sink.events.isEmpty(), "successful prediction emits no error diagnostic");

        Optional<SeedPredictionBatch> cached = service.predict(request);
        assertEquals(Optional.of(batch), cached);
        assertEquals(afterPredict.revision(), survey.snapshot(SeedTestSupport.SCOPE, 0).revision(),
                "same request neither rewrites nor bumps revision");
        SurveySnapshot beforeDirectRepeat = survey.snapshot(SeedTestSupport.SCOPE, 0);
        PredictionWritePort.survey(survey).writeBatch(SeedTestSupport.SCOPE, batch);
        assertEquals(beforeDirectRepeat, survey.snapshot(SeedTestSupport.SCOPE, 0),
                "P117 ignores an equal predicted batch");

        SurveySnapshot reopened = reopenSurvey().snapshot(SeedTestSupport.SCOPE, 0);
        assertEquals(beforeDirectRepeat, reopened);
        assertEquals(EvidenceGrade.MEASURED, reopened.deposit("measured-1").orElseThrow().grade());
        assertEquals(EvidenceGrade.INFERRED, reopened.deposit("inferred-1").orElseThrow().grade());
        assertTrue(batch.records().stream().allMatch(deposit ->
                reopened.deposit(deposit.id()).orElseThrow().grade() == EvidenceGrade.PREDICTED));
    }

    @Test
    void conflictedBatchIsRejectedAsAWholeAndExistingMeasuredSurvives() {
        survey.recordMeasured(SeedTestSupport.SCOPE,
                SeedTestSupport.measured("measured-1", IRON, 1, 20L, 30L, IRON_BOUNDS));
        SurveySnapshot before = survey.snapshot(SeedTestSupport.SCOPE, 0);
        SeedPredictionBatch.Provenance provenance = new SeedPredictionBatch.Provenance(
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION, DIGEST, SeedTestSupport.GAME,
                SeedTestSupport.GTNH, "test-prng", "ore-v1", "oil-v1");
        Deposit conflicting = SeedTestSupport.predicted("measured-1", IRON, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, DIGEST, IRON_BOUNDS);
        Deposit fresh = SeedTestSupport.predicted("pred-fresh", TIN, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, DIGEST, TIN_BOUNDS);
        SeedPredictionBatch both = SeedPredictionBatch.create(provenance, List.of(fresh, conflicting));

        assertThrows(RuntimeException.class,
                () -> PredictionWritePort.survey(survey).writeBatch(SeedTestSupport.SCOPE, both));
        SurveySnapshot after = survey.snapshot(SeedTestSupport.SCOPE, 0);
        assertEquals(before, after, "no partial fresh prediction and no overwrite");
        assertTrue(after.deposit("pred-fresh").isEmpty());
        assertEquals(EvidenceGrade.MEASURED, after.deposit("measured-1").orElseThrow().grade());
        assertEquals(IRON, after.deposit("measured-1").orElseThrow().primaryKey());

        SeedPredictionBatch empty = SeedPredictionBatch.create(provenance, List.of());
        PredictionWritePort.survey(survey).writeBatch(SeedTestSupport.SCOPE, empty);
        assertEquals(before, survey.snapshot(SeedTestSupport.SCOPE, 0), "empty batch is a no-op");
    }

    @Test
    void validateAndInferReadRealSurveyFactsWithoutWriting() {
        survey.recordMeasured(SeedTestSupport.SCOPE,
                SeedTestSupport.measured("obs-iron", IRON, 1, 20L, 30L, IRON_BOUNDS));
        survey.recordMeasured(SeedTestSupport.SCOPE,
                SeedTestSupport.measured("obs-copper", COPPER, 1, 20L, 30L, COPPER_BOUNDS));
        survey.recordScan(SeedTestSupport.SCOPE, SeedTestSupport.completeScan(LEFT, 20L, 3L));

        SeedTestSupport.TestModel model = new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, GENERATOR);
        SeedModelRegistry registry = SeedTestSupport.registry(model);
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedToolService service = new SeedToolService(registry, survey, new SeedDiagnostics(sink));
        assertTrue(service.open("42", SeedTestSupport.SCOPE, 0));
        SeedSessionId id = service.sessionId().orElseThrow();
        SeedPredictionRequest request = SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION);
        SeedPredictionBatch batch = service.predict(request).orElseThrow();
        assertEquals(4, batch.records().size());

        SurveySnapshot beforeValidate = survey.snapshot(SeedTestSupport.SCOPE, 0);
        PredictionValidationReport report = service.validate(request);
        assertTrue(report.available());
        assertEquals(4, report.totalPredictions());
        assertEquals(2, report.hitCount());
        assertEquals(1, report.missCount());
        assertEquals(1, report.pendingCount());
        assertEquals(0.75d, report.coverage(), 1.0e-9);
        assertEquals(List.of(), report.measuredOnly());
        assertEquals(30L, report.observedAtTick());
        assertEquals(3L, report.worldRevision());
        Map<String, PredictionValidationReport.Outcome> byPredictionId = new LinkedHashMap<>();
        for (PredictionValidationReport.PredictionResult result : report.predictions()) {
            byPredictionId.put(result.predictionId(), result.outcome());
        }
        Map<String, PredictionValidationReport.Outcome> byKey = new LinkedHashMap<>();
        for (Deposit record : batch.records()) {
            byKey.put(record.primaryKey(), byPredictionId.get(record.id()));
        }
        assertEquals(Map.of(IRON, PredictionValidationReport.Outcome.HIT,
                COPPER, PredictionValidationReport.Outcome.HIT,
                TIN, PredictionValidationReport.Outcome.MISS,
                GOLD, PredictionValidationReport.Outcome.PENDING), byKey);
        assertEquals(beforeValidate, survey.snapshot(SeedTestSupport.SCOPE, 0), "validation is read-only");
        assertTrue(sink.events.isEmpty());

        SeedInferenceResult inference = service.infer(new SeedInferenceRequest(103L, 2, 0,
                SeedTestSupport.BOX, SeedTestSupport.VEIN_ONLY, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, SeedInferenceRequest.MAX_CANDIDATES,
                SeedInferenceRequest.MAX_OBSERVED));
        assertEquals(SeedInferenceResult.Status.AMBIGUOUS, inference.status());
        assertEquals(2, inference.candidates().size());
        assertEquals(2, inference.observedSamples(), "predicted records never count as observations");
        assertEquals(2, service.activeSession().orElseThrow().candidateCount());
        assertTrue(inference.candidates().stream().allMatch(candidate ->
                candidate.hits() == 1 && candidate.misses() == 1 && candidate.pending() == 1));
        assertEquals(beforeValidate, survey.snapshot(SeedTestSupport.SCOPE, 0), "inference is read-only");
        assertTrue(sink.events.isEmpty());

        SurveySnapshot persisted = reopenSurvey().snapshot(SeedTestSupport.SCOPE, 0);
        assertEquals(beforeValidate, persisted);
        assertTrue(persisted.deposit(batch.records().get(0).id()).orElseThrow().grade().isPrediction());
    }

    @Test
    void observationReadFailureAndMissingSessionAreExplicitAndNeverWrite() {
        SeedTestSupport.TestModel model = new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, GENERATOR);
        SeedModelRegistry registry = SeedTestSupport.registry(model);
        SeedTestSupport.RecordingPort port = new SeedTestSupport.RecordingPort();
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedToolService service = new SeedToolService(registry, port, new SeedDiagnostics(sink),
                (scope, dimension, box) -> {
                    throw new IllegalStateException("read failed " + SeedTestSupport.SECRET_TEXT);
                });
        assertTrue(service.open("42", SeedTestSupport.SCOPE, 0));
        SeedSessionId id = service.sessionId().orElseThrow();
        SeedPredictionRequest request = SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION);

        SeedInferenceResult inference = service.infer(SeedTestSupport.inferenceRequest(103L, 2,
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION));
        assertEquals(SeedInferenceResult.Status.MODEL_UNAVAILABLE, inference.status());
        assertTrue(inference.candidates().isEmpty());
        assertEquals(Optional.of(SeedDiagnostics.CODE_OBSERVATION_UNAVAILABLE), service.lastReason());
        PredictionValidationReport report = service.validate(request);
        assertFalse(report.available());
        assertEquals(SeedDiagnostics.CODE_VALIDATION_UNAVAILABLE, report.code());
        assertTrue(report.predictions().isEmpty());
        assertTrue(report.measuredOnly().isEmpty());
        assertEquals(0, port.calls, "neither read failure path performs a prediction write");
        assertTrue(sink.events.stream().noneMatch(event -> event.toString().contains(SeedTestSupport.SECRET_TEXT)));
        assertTrue(sink.events.stream().allMatch(event ->
                SeedPrivacy.DIAGNOSTIC_FIELD_NAMES.containsAll(event.fields().keySet())));

        service.close();
        PredictionValidationReport noSession = service.validate(request);
        assertFalse(noSession.available());
        assertEquals(SeedDiagnostics.CODE_SESSION_INVALID, noSession.code());
        assertEquals(Optional.of(SeedDiagnostics.CODE_SESSION_INVALID), service.lastReason());
        assertEquals(0, port.calls);
    }

    @Test
    void moduleIsDefaultOffDoesNotAutoStartAndDisableClearsSeedAndCandidates() {
        survey.recordMeasured(SeedTestSupport.SCOPE,
                SeedTestSupport.measured("obs-iron", IRON, 1, 20L, 30L, IRON_BOUNDS));
        survey.recordMeasured(SeedTestSupport.SCOPE,
                SeedTestSupport.measured("obs-copper", COPPER, 1, 20L, 30L, COPPER_BOUNDS));
        SeedTestSupport.TestModel model = new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, GENERATOR);
        SeedModelRegistry registry = SeedTestSupport.registry(model);
        SeedModule module = new SeedModule(registry, survey);
        assertEquals("seed", module.descriptor().id().value());
        assertEquals(ModuleSide.CLIENT, module.descriptor().side());
        assertFalse(module.descriptor().required());
        assertFalse(module.descriptor().defaultEnabled());
        assertEquals(Set.of(new com.gtnhrts.rts.api.module.ModuleId("core")), module.descriptor().requires());
        assertFalse(module.isEnabled());
        assertTrue(module.service().isEmpty());
        assertEquals(registry, module.models());
        SurveySnapshot beforeEnable = survey.snapshot(SeedTestSupport.SCOPE, 0);

        module.onEnable(null);
        assertTrue(module.isEnabled());
        SeedToolService first = module.service().orElseThrow();
        assertFalse(first.hasActiveSession(), "enabling never opens a seed session");
        assertEquals(beforeEnable, survey.snapshot(SeedTestSupport.SCOPE, 0), "enabling writes nothing");
        assertTrue(first.open("42", SeedTestSupport.SCOPE, 0));
        SeedSession oldSession = first.activeSession().orElseThrow();
        SeedInferenceResult inference = first.infer(SeedTestSupport.inferenceRequest(103L, 2,
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION));
        assertEquals(SeedInferenceResult.Status.AMBIGUOUS, inference.status());
        assertEquals(2, oldSession.candidateCount());
        SurveySnapshot beforeDisable = survey.snapshot(SeedTestSupport.SCOPE, 0);

        module.onDisable(null);
        assertFalse(module.isEnabled());
        assertTrue(module.service().isEmpty());
        assertFalse(first.hasActiveSession());
        assertFalse(oldSession.isActive());
        assertEquals(0, oldSession.candidateCount());
        assertThrows(IllegalStateException.class, oldSession::inputForModel);
        assertEquals(beforeDisable, survey.snapshot(SeedTestSupport.SCOPE, 0),
                "disable keeps all P117 survey records without writes");

        module.onEnable(null);
        SeedToolService second = module.service().orElseThrow();
        assertNotSame(first, second);
        assertFalse(second.hasActiveSession(), "re-enable never revives the old seed/session");
        assertEquals(beforeDisable, survey.snapshot(SeedTestSupport.SCOPE, 0));
        module.onUnload(null);
        assertFalse(module.isEnabled());
        assertTrue(module.service().isEmpty());

        SeedModule discovered = new SeedModule();
        assertFalse(discovered.isEnabled());
        discovered.onEnable(null);
        assertTrue(discovered.isEnabled());
        assertTrue(discovered.service().isEmpty(), "no store means unavailable, not auto-created storage");
        discovered.onDisable(null);
    }
}
