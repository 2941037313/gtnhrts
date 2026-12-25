package com.gtnhrts.rts.addons.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.data.ScopeKey;
import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongFunction;
import org.junit.jupiter.api.Test;

final class SeedPredictionTest {

    private static final String ORE = "gt:iron_ore";
    private static final String OTHER_ORE = "gt:copper_ore";
    private static final String FLUID = "fluid:oil";

    private static final LongFunction<List<SeedModel.Prediction>> RICH = seed -> seed == 42L
            ? List.of(
                    SeedTestSupport.vein(1, 10, 1, 4, 12, 4, ORE),
                    SeedTestSupport.vein(14, 10, 14, 20, 12, 18, ORE),
                    SeedTestSupport.oil(2, 20, 2, 5, 24, 5, FLUID, 120.5, 3.25),
                    SeedTestSupport.vein(30, 10, 30, 31, 10, 31, ORE),
                    SeedTestSupport.oil(2, 20, 2, 5, 24, 5, FLUID, 999.0, 9.0))
            : List.of();

    private static SeedToolService service(SeedModelRegistry registry, SeedTestSupport.RecordingPort port,
            SeedTestSupport.RecordingSink sink) {
        SeedToolService service = new SeedToolService(registry, port, new SeedDiagnostics(sink),
                (scope, dimension, box) -> SeedTestSupport.snapshot(List.of(), List.of()));
        assertTrue(service.open(" 42 ", SeedTestSupport.SCOPE, 0));
        return service;
    }

    @Test
    void registryRequiresVerifiedDigestVectorEnvironmentAndRejectsDuplicates() {
        SeedModelRegistry registry = new SeedModelRegistry(SeedTestSupport.GAME, SeedTestSupport.GTNH);
        LongFunction<List<SeedModel.Prediction>> generator = value ->
                List.of(SeedTestSupport.singletonVein(1, 10, 1, ORE));
        SeedTestSupport.TestModel good = new SeedTestSupport.TestModel("good", "1", generator);
        assertTrue(registry.register(good));
        assertTrue(registry.find("good", "1").isPresent());
        assertFalse(registry.register(new SeedTestSupport.TestModel("good", "1", generator)), "duplicate pair");
        assertTrue(registry.register(new SeedTestSupport.TestModel("good", "2", generator)), "same id new version");
        assertEquals(2, registry.size());
        assertEquals(List.of("good@1", "good@2"),
                registry.models().stream().map(model -> model.id() + "@" + model.version()).toList());

        assertTrue(new SeedModelRegistry(SeedTestSupport.GAME, "2.9.4")
                .register(new SeedTestSupport.TestModel("env", "1", generator)) == false, "gtnh mismatch");
        assertTrue(new SeedModelRegistry("1.8.9", SeedTestSupport.GTNH)
                .register(new SeedTestSupport.TestModel("env", "1", generator)) == false, "mc mismatch");
        assertFalse(registry.register(new SeedTestSupport.TestModel("self", "1", generator).selfTest(false)));
        assertFalse(registry.register(new SeedTestSupport.TestModel("digest", "1", generator)
                .vectorDigest("not-the-model-digest")));
        assertFalse(registry.register(new SeedTestSupport.TestModel("vector", "1", generator)
                .vectorExpected(List.of(SeedTestSupport.singletonVein(2, 10, 2, ORE)))));
        assertFalse(registry.register(new SeedTestSupport.TestModel("game", "1", generator)
                .gameVersions(Set.of("1.8.9"))));
        assertFalse(registry.register(new SeedTestSupport.TestModel("bad id", "1", generator)));
        SeedTestSupport.TestModel badAlgorithm = new SeedTestSupport.TestModel("alg", "1", generator);
        badAlgorithm.randomAlgorithm = "";
        assertFalse(registry.register(badAlgorithm));
        SeedTestSupport.TestModel throwing = new SeedTestSupport.TestModel("throws", "1", generator);
        throwing.selfTestPasses = true;
        throwing.vectorExpected = List.of();
        // Registry independently compares normalized predict output with the vector expected list.
        assertFalse(registry.register(throwing));
        assertEquals(2, registry.size(), "rejected models never enter the registry");
    }

    @Test
    void predictionClipsFiltersDeduplicatesSortsAndPersistsOnlyPredictedThroughPort() {
        SeedTestSupport.TestModel model = new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, RICH);
        SeedModelRegistry registry = SeedTestSupport.registry(model);
        SeedTestSupport.RecordingPort port = new SeedTestSupport.RecordingPort();
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedToolService service = service(registry, port, sink);
        SeedSessionId id = service.sessionId().orElseThrow();

        Optional<SeedPredictionBatch> first = service.predict(SeedTestSupport.predictionRequest(id,
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION));
        assertTrue(first.isPresent());
        SeedPredictionBatch batch = first.get();
        assertEquals(1, port.calls);
        assertEquals(SeedTestSupport.SCOPE, port.lastScope);
        assertEquals(batch, port.batches.get(0));
        assertEquals(3, batch.records().size(), "outside + duplicate oil dropped, clipped vein kept");
        assertTrue(batch.records().stream().allMatch(deposit -> deposit.grade() == EvidenceGrade.PREDICTED));
        assertTrue(batch.records().stream().allMatch(deposit -> deposit.samples() == 0));
        assertTrue(batch.records().stream().allMatch(deposit -> deposit.firstSeenTick() == 0
                && deposit.lastSeenTick() == 0));
        assertTrue(batch.records().stream().allMatch(deposit -> deposit.modelId().equals(model.id())
                && deposit.modelVersion().equals(model.version()) && deposit.modelDigest().equals(model.digest())));
        assertTrue(batch.records().stream().allMatch(deposit -> SeedTestSupport.BOX.contains(deposit.bounds())));
        assertTrue(batch.records().stream().allMatch(deposit -> deposit.source().startsWith("seed-predict:")));
        assertTrue(batch.records().stream().allMatch(deposit -> deposit.id().startsWith("pred-")
                && deposit.id().length() <= 160));
        assertEquals(List.of(ORE, ORE, FLUID),
                batch.records().stream().map(Deposit::primaryKey).toList());
        assertEquals(List.of(DepositKind.VEIN, DepositKind.VEIN, DepositKind.OIL_FIELD),
                batch.records().stream().map(Deposit::kind).toList());
        assertEquals(new ScanScope(14, 10, 14, 15, 12, 15), batch.records().get(1).bounds());
        Deposit oil = batch.records().get(2);
        assertEquals(120.5, oil.pressureKpa());
        assertEquals(3.25, oil.yieldMbPerTick());
        assertEquals(SeedTestSupport.MODEL_VERSION, batch.provenance().modelVersion());
        assertEquals(SeedTestSupport.GAME, batch.provenance().gameVersion());
        assertEquals(64, batch.digest().length());
        assertTrue(batch.digest().matches("[0-9a-f]{64}"));
        assertEquals(SeedPredictionBatch.deriveBatchId(batch.digest()), batch.batchId());
        assertEquals(SeedPredictionBatch.computeDigest(batch.provenance(), batch.records()), batch.digest());
        assertFalse(batch.toString().contains(SeedTestSupport.SECRET_TEXT));
        assertTrue(sink.events.isEmpty());

        Optional<SeedPredictionBatch> repeated = service.predict(SeedTestSupport.predictionRequest(id,
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION));
        assertEquals(first, repeated);
        assertEquals(1, port.calls, "same session/request returns cached batch without rewriting");
        assertEquals(1, port.batches.size());
        assertTrue(service.lastReason().isEmpty());

        SeedPredictionRequest onlyVeins = SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, SeedTestSupport.BOX, SeedTestSupport.VEIN_ONLY,
                SeedPredictionRequest.DEFAULT_MAX_CHUNKS, SeedPredictionRequest.DEFAULT_MAX_DEPOSITS);
        SeedPredictionBatch filtered = service.predict(onlyVeins).orElseThrow();
        assertEquals(2, filtered.records().size());
        assertTrue(filtered.records().stream().allMatch(deposit -> deposit.kind() == DepositKind.VEIN));
        assertEquals(2, port.calls);
        assertNotEquals(batch.digest(), filtered.digest());

        assertThrows(IllegalArgumentException.class, () -> new SeedPredictionBatch(batch.batchId(),
                batch.provenance(), batch.records(), "0".repeat(64)));
    }

    @Test
    void budgetsRejectBeforeModelInvocationAndOverLimitOutputNeverWrites() {
        AtomicInteger calls = new AtomicInteger();
        SeedTestSupport.TestModel model = new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, value -> {
                    calls.incrementAndGet();
                    return List.of(SeedTestSupport.singletonVein(1, 10, 1, ORE),
                            SeedTestSupport.singletonVein(2, 10, 2, ORE));
                });
        SeedModelRegistry registry = SeedTestSupport.registry(model);
        calls.set(0);
        SeedTestSupport.RecordingPort port = new SeedTestSupport.RecordingPort();
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedToolService service = service(registry, port, sink);
        SeedSessionId id = service.sessionId().orElseThrow();

        ScanScope threeChunkColumns = ScanScope.of(0, 0, 0, 32, 64, 0);
        assertTrue(service.predict(SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, threeChunkColumns, SeedTestSupport.ALL_KINDS, 2, 256)).isEmpty());
        assertEquals(Optional.of(SeedDiagnostics.CODE_BUDGET_EXCEEDED), service.lastReason());
        assertEquals(0, calls.get(), "box chunk budget is checked before the model");

        assertTrue(service.predict(SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, SeedTestSupport.BOX, SeedTestSupport.ALL_KINDS, 1025, 256)).isEmpty());
        assertTrue(service.predict(SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, SeedTestSupport.BOX, SeedTestSupport.ALL_KINDS, 1024, 257)).isEmpty());
        ScanScope fortyByFortyChunks = ScanScope.of(0, 0, 0, 16 * 40 - 1, 0, 16 * 40 - 1);
        assertTrue(service.predict(SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, fortyByFortyChunks, SeedTestSupport.ALL_KINDS,
                1024, 256)).isEmpty());
        assertEquals(0, calls.get(), "invalid chunk/deposit budgets never invoke the model");
        assertEquals(0, port.calls);

        assertTrue(service.predict(SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, SeedTestSupport.BOX, SeedTestSupport.ALL_KINDS, 1024, 1)).isEmpty());
        assertEquals(1, calls.get(), "raw output larger than maxDeposits is stopped before write");
        assertEquals(0, port.calls);
        assertEquals(Optional.of(SeedDiagnostics.CODE_BUDGET_EXCEEDED), service.lastReason());
        assertTrue(sink.events.stream().allMatch(event -> event.reasonCode().equals(SeedDiagnostics.CODE_BUDGET_EXCEEDED)));
        for (DiagnosticEvent event : sink.events) {
            assertTrue(SeedPrivacy.DIAGNOSTIC_FIELD_NAMES.containsAll(event.fields().keySet()));
            assertFalse(event.toString().contains(SeedTestSupport.SECRET_TEXT));
        }
        assertEquals("1", sink.events.get(sink.events.size() - 1).fields().get("limit"));
    }

    @Test
    void sessionBindingInactiveSessionAndMissingModelFailClosedWithZeroWrites() {
        SeedTestSupport.TestModel model = new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, value -> List.of(SeedTestSupport.singletonVein(1, 10, 1, ORE)));
        SeedModelRegistry registry = SeedTestSupport.registry(model);
        int callsAfterRegistration = model.predictCalls;
        SeedSession session = SeedTestSupport.session(77L);
        SeedPredictor predictor = new SeedPredictor(registry);
        SeedPredictionRequest wrongSession = SeedTestSupport.predictionRequest(SeedSessionId.random(),
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION);
        SeedPredictor.Failure failure = assertThrows(SeedPredictor.Failure.class,
                () -> predictor.predict(session, wrongSession));
        assertEquals(SeedDiagnostics.CODE_SESSION_INVALID, failure.reasonCode());
        SeedPredictionRequest wrongScope = new SeedPredictionRequest(session.id(),
                ScopeKey.of(com.gtnhrts.rts.api.data.ScopeId.solo("OtherWorld")).value(), 0,
                SeedTestSupport.BOX, SeedTestSupport.ALL_KINDS, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, 1024, 256);
        assertEquals(SeedDiagnostics.CODE_REQUEST_INVALID,
                assertThrows(SeedPredictor.Failure.class, () -> predictor.predict(session, wrongScope)).reasonCode());
        SeedPredictionRequest wrongDimension = new SeedPredictionRequest(session.id(), SeedTestSupport.SCOPE_KEY,
                1, SeedTestSupport.BOX, SeedTestSupport.ALL_KINDS, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, 1024, 256);
        assertEquals(SeedDiagnostics.CODE_REQUEST_INVALID,
                assertThrows(SeedPredictor.Failure.class,
                        () -> predictor.predict(session, wrongDimension)).reasonCode());
        assertEquals(callsAfterRegistration, model.predictCalls, "binding failures happen before model call");
        assertTrue(predictor.predict(session, SeedTestSupport.predictionRequest(session.id(),
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION)).records().size() == 1);
        session.invalidate();
        assertEquals(SeedDiagnostics.CODE_SESSION_INVALID,
                assertThrows(SeedPredictor.Failure.class, () -> predictor.predict(session,
                        SeedTestSupport.predictionRequest(session.id(), SeedTestSupport.MODEL_ID,
                                SeedTestSupport.MODEL_VERSION))).reasonCode());

        SeedTestSupport.RecordingPort port = new SeedTestSupport.RecordingPort();
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedToolService service = new SeedToolService(registry, port, new SeedDiagnostics(sink),
                (scope, dim, box) -> SeedTestSupport.snapshot(List.of(), List.of()));
        assertTrue(service.predict(SeedTestSupport.predictionRequest(SeedSessionId.random(),
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION)).isEmpty(), "no active session");
        assertEquals(Optional.of(SeedDiagnostics.CODE_SESSION_INVALID), service.lastReason());
        assertTrue(service.open("77", SeedTestSupport.SCOPE, 0));
        SeedSessionId id = service.sessionId().orElseThrow();
        Optional<SeedPredictionBatch> missing = service.predict(SeedTestSupport.predictionRequest(id,
                "not-registered", "1"));
        assertTrue(missing.isEmpty());
        assertEquals(Optional.of(SeedDiagnostics.CODE_MODEL_UNAVAILABLE), service.lastReason());
        assertEquals(0, port.calls);
        assertTrue(sink.events.stream().anyMatch(event -> event.reasonCode().equals(SeedDiagnostics.CODE_MODEL_UNAVAILABLE)));

        assertTrue(service.open("78", SeedTestSupport.SCOPE, 0));
        SeedSessionId newId = service.sessionId().orElseThrow();
        assertNotEquals(id, newId);
        assertTrue(service.predict(SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION)).isEmpty(), "old session id is stale after new open");
        assertEquals(Optional.of(SeedDiagnostics.CODE_SESSION_INVALID), service.lastReason());
        assertEquals(0, port.calls);
        assertTrue(service.close());
        assertEquals(Optional.empty(), service.sessionId());
        assertTrue(service.predict(SeedTestSupport.predictionRequest(newId, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION)).isEmpty());
        assertEquals(0, port.calls);
    }

    @Test
    void brokenModelNullOutputAndInvalidPredictionAreUnavailableWithoutLeakingText() {
        AtomicBoolean broken = new AtomicBoolean(false);
        AtomicReference<List<SeedModel.Prediction>> output = new AtomicReference<>(
                List.of(SeedTestSupport.singletonVein(1, 10, 1, ORE)));
        SeedTestSupport.TestModel model = new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, value -> {
                    if (broken.get()) {
                        throw new IllegalStateException("model failure " + SeedTestSupport.SECRET_TEXT);
                    }
                    return output.get();
                });
        SeedModelRegistry registry = SeedTestSupport.registry(model);
        SeedTestSupport.RecordingPort port = new SeedTestSupport.RecordingPort();
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedToolService service = service(registry, port, sink);
        SeedSessionId id = service.sessionId().orElseThrow();
        SeedPredictionRequest request = SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION);
        int baseCalls = model.predictCalls;
        broken.set(true);
        assertTrue(service.predict(request).isEmpty());
        assertEquals(Optional.of(SeedDiagnostics.CODE_MODEL_UNAVAILABLE), service.lastReason());
        assertEquals(0, port.calls);
        assertTrue(sink.events.stream().noneMatch(event -> event.toString().contains(SeedTestSupport.SECRET_TEXT)));
        assertTrue(sink.events.stream().allMatch(event -> event.reasonCode().equals(SeedDiagnostics.CODE_MODEL_UNAVAILABLE)));
        assertEquals(baseCalls + 1, model.predictCalls);

        broken.set(false);
        output.set(null);
        assertTrue(service.predict(request).isEmpty());
        assertEquals(Optional.of(SeedDiagnostics.CODE_MODEL_UNAVAILABLE), service.lastReason());
        output.set(Arrays.asList(SeedTestSupport.singletonVein(1, 10, 1, ORE), null));
        assertTrue(service.predict(request).isEmpty());
        assertEquals(Optional.of(SeedDiagnostics.CODE_MODEL_UNAVAILABLE), service.lastReason());
        output.set(List.of(SeedTestSupport.singletonVein(999, 10, 999, ORE)));
        SeedPredictionBatch empty = service.predict(request).orElseThrow();
        assertEquals(0, empty.records().size());
        assertEquals(1, port.calls, "empty batch has no duplicate/stale writes before it");
        assertEquals(Optional.empty(), service.lastReason());
    }

    @Test
    void writeFailureIsExplicitNotCachedAndAnExplicitRetryCanSucceed() {
        SeedTestSupport.TestModel model = new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, value -> List.of(SeedTestSupport.singletonVein(1, 10, 1, ORE)));
        SeedModelRegistry registry = SeedTestSupport.registry(model);
        SeedTestSupport.RecordingPort port = new SeedTestSupport.RecordingPort();
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedToolService service = service(registry, port, sink);
        SeedSessionId id = service.sessionId().orElseThrow();
        SeedPredictionRequest request = SeedTestSupport.predictionRequest(id, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION);
        port.fail = true;
        assertTrue(service.predict(request).isEmpty());
        assertEquals(1, port.calls);
        assertTrue(port.batches.isEmpty());
        assertEquals(Optional.of(SeedDiagnostics.CODE_WRITE_FAILED), service.lastReason());
        DiagnosticEvent writeFailure = sink.events.get(sink.events.size() - 1);
        assertEquals(SeedDiagnostics.CODE_WRITE_FAILED, writeFailure.reasonCode());
        assertTrue(SeedPrivacy.DIAGNOSTIC_FIELD_NAMES.containsAll(writeFailure.fields().keySet()));
        assertFalse(writeFailure.toString().contains(SeedTestSupport.SECRET_TEXT));
        assertEquals(1, port.calls, "failure does not auto-retry");

        port.fail = false;
        SeedPredictionBatch success = service.predict(request).orElseThrow();
        assertEquals(1, success.records().size());
        assertEquals(2, port.calls);
        assertEquals(1, port.batches.size());
        assertEquals(Optional.empty(), service.lastReason());
        SeedPredictionBatch cached = service.predict(request).orElseThrow();
        assertEquals(success, cached);
        assertEquals(2, port.calls);
        assertEquals(1, port.batches.size());

        assertTrue(service.open("900", SeedTestSupport.SCOPE, 0));
        assertTrue(service.predict(request).isEmpty(), "previous session request cannot reuse cache");
        assertEquals(2, port.calls);
    }
}
