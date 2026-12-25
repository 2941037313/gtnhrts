package com.gtnhrts.rts.addons.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.ScanScope;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongFunction;
import org.junit.jupiter.api.Test;

final class SeedInferenceTest {

    private static final String IRON = "gt:iron_ore";
    private static final String COPPER = "gt:copper_ore";
    private static final String GOLD = "gt:gold_ore";
    private static final ScanScope IRON_BOX = ScanScope.at(new BlockPos(1, 10, 1));
    private static final ScanScope COPPER_BOX = ScanScope.at(new BlockPos(5, 10, 5));
    private static final ScanScope GOLD_BOX = ScanScope.at(new BlockPos(7, 10, 7));

    private static final LongFunction<List<SeedModel.Prediction>> GENERATOR = seedValue -> {
        if (seedValue == 101L) {
            return List.of(SeedTestSupport.singletonVein(1, 10, 1, IRON),
                    SeedTestSupport.singletonVein(5, 10, 5, COPPER));
        }
        if (seedValue == 102L) {
            return List.of(SeedTestSupport.singletonVein(1, 10, 1, IRON));
        }
        if (seedValue == 103L || seedValue == 104L) {
            return List.of(SeedTestSupport.singletonVein(1, 10, 1, IRON),
                    SeedTestSupport.singletonVein(7, 10, 7, GOLD));
        }
        if (seedValue == 100L) {
            return List.of(SeedTestSupport.singletonVein(7, 10, 7, GOLD));
        }
        if (seedValue == 105L) {
            throw new IllegalStateException("simulated model failure " + SeedTestSupport.SECRET_TEXT);
        }
        return List.of();
    };

    private static SeedModelRegistry registry(SeedTestSupport.TestModel model) {
        return SeedTestSupport.registry(model);
    }

    private static SeedTestSupport.TestModel model() {
        return new SeedTestSupport.TestModel(SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION, GENERATOR);
    }

    @Test
    void uniqueCandidateWinsOnHitsAndExposesOnlyOpaqueCounters() {
        SeedTestSupport.TestModel model = model();
        SeedModelRegistry registry = registry(model);
        SeedInference inference = new SeedInference();
        List<Deposit> observations = observations();
        SeedInferenceResult result = inference.infer(registry,
                SeedTestSupport.inferenceRequest(101L, 1, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION), observations);

        assertEquals(SeedInferenceResult.Status.UNIQUE, result.status());
        assertEquals(1, result.testedCandidates());
        assertEquals(2, result.observedSamples(), "only MEASURED deposits in box/kinds are observed");
        assertEquals(1, result.candidates().size());
        SeedCandidate candidate = result.candidates().get(0);
        assertEquals(2, candidate.hits());
        assertEquals(0, candidate.misses());
        assertEquals(0, candidate.pending());
        assertEquals(1, candidate.rank());
        assertTrue(candidate.candidateId().startsWith("cand-"));
        assertEquals(List.of("candidateId", "hits", "misses", "pending", "rank"),
                java.util.Arrays.stream(SeedCandidate.class.getRecordComponents()).map(c -> c.getName()).toList());
        assertFalse(result.toString().contains(SeedTestSupport.SECRET_TEXT));
        assertFalse(result.candidates().get(0).toString().contains(SeedTestSupport.SECRET_TEXT));
        assertEquals(model.predictCalls, 1 + 1, "one registry self-vector call + one candidate call");
    }

    @Test
    void moreHitsBeatFewerMissesAndExactTopTieIsAmbiguous() {
        SeedModelRegistry registry = registry(model());
        SeedInference inference = new SeedInference();
        List<Deposit> observations = observations();

        SeedInferenceResult best = inference.infer(registry,
                SeedTestSupport.inferenceRequest(102L, 3, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION), observations);
        assertEquals(SeedInferenceResult.Status.UNIQUE, best.status());
        assertEquals(3, best.candidates().size());
        assertEquals(List.of(1, 2, 3), best.candidates().stream().map(SeedCandidate::rank).toList());
        assertEquals(new Counts(1, 0, 1), counts(best.candidates().get(0)));
        assertEquals(new Counts(1, 1, 1), counts(best.candidates().get(1)));
        assertEquals(new Counts(1, 1, 1), counts(best.candidates().get(2)));
        assertEquals(1, inference.infer(registry,
                SeedTestSupport.inferenceRequest(102L, 1, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION), observations).candidates().get(0).hits());

        SeedInferenceResult ambiguous = inference.infer(registry,
                SeedTestSupport.inferenceRequest(103L, 2, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION), observations);
        assertEquals(SeedInferenceResult.Status.AMBIGUOUS, ambiguous.status());
        assertEquals(2, ambiguous.candidates().size());
        assertEquals(new Counts(1, 1, 1), counts(ambiguous.candidates().get(0)));
        assertEquals(new Counts(1, 1, 1), counts(ambiguous.candidates().get(1)));
        assertNotEquals(ambiguous.candidates().get(0).candidateId(),
                ambiguous.candidates().get(1).candidateId());

        SeedInferenceResult topWithMoreHits = inference.infer(registry,
                SeedTestSupport.inferenceRequest(101L, 4, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION), observations);
        assertEquals(SeedInferenceResult.Status.UNIQUE, topWithMoreHits.status());
        assertEquals(new Counts(2, 0, 0), counts(topWithMoreHits.candidates().get(0)));
        assertEquals(4, topWithMoreHits.candidates().size());
    }

    @Test
    void noMatchOnlyUnobservedSamplesAndMissingOrBrokenModelAreExplicit() {
        SeedTestSupport.TestModel model = model();
        SeedModelRegistry registry = registry(model);
        SeedInference inference = new SeedInference();
        List<Deposit> observations = observations();
        int baseCalls = model.predictCalls;

        SeedInferenceResult noMatch = inference.infer(registry,
                SeedTestSupport.inferenceRequest(100L, 1, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION), observations);
        assertEquals(SeedInferenceResult.Status.NO_MATCH, noMatch.status());
        assertTrue(noMatch.candidates().isEmpty());
        assertEquals(1, noMatch.testedCandidates());
        assertEquals(2, noMatch.observedSamples());
        assertEquals(baseCalls + 1, model.predictCalls);

        SeedInferenceResult emptyPrediction = inference.infer(registry,
                SeedTestSupport.inferenceRequest(99L, 1, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION), observations);
        assertEquals(SeedInferenceResult.Status.NO_MATCH, emptyPrediction.status());
        assertTrue(emptyPrediction.candidates().isEmpty());

        List<Deposit> onlyUnobserved = List.of(
                SeedTestSupport.inferred("inf", IRON, 10L, IRON_BOX),
                SeedTestSupport.depleted("dep", IRON, 10L, IRON_BOX),
                SeedTestSupport.predicted("pred", IRON, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION, "digest-test-model-1.0", IRON_BOX));
        int callsBefore = model.predictCalls;
        SeedInferenceResult noneObserved = inference.infer(registry,
                SeedTestSupport.inferenceRequest(101L, 1, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION), onlyUnobserved);
        assertEquals(SeedInferenceResult.Status.NO_MATCH, noneObserved.status());
        assertEquals(0, noneObserved.observedSamples());
        assertEquals(0, noneObserved.testedCandidates());
        assertEquals(callsBefore, model.predictCalls, "PREDICTED/INFERRED/DEPLETED never seed inference");

        SeedInferenceResult missingModel = inference.infer(registry,
                SeedTestSupport.inferenceRequest(101L, 1, "missing-model", "1"), observations);
        assertEquals(SeedInferenceResult.Status.MODEL_UNAVAILABLE, missingModel.status());
        assertTrue(missingModel.candidates().isEmpty());
        assertEquals(0, missingModel.testedCandidates());

        SeedInferenceResult broken = inference.infer(registry,
                SeedTestSupport.inferenceRequest(105L, 1, SeedTestSupport.MODEL_ID,
                        SeedTestSupport.MODEL_VERSION), observations);
        assertEquals(SeedInferenceResult.Status.MODEL_UNAVAILABLE, broken.status());
        assertTrue(broken.candidates().isEmpty());
        assertFalse(broken.toString().contains(SeedTestSupport.SECRET_TEXT));
    }

    @Test
    void hardBudgetsAndOverflowRejectBeforeAnyCandidateModelCall() {
        SeedTestSupport.TestModel model = model();
        SeedModelRegistry registry = registry(model);
        SeedInference inference = new SeedInference();
        List<Deposit> observations = observations();
        int baseCalls = model.predictCalls;

        SeedInferenceRequest tooWide = new SeedInferenceRequest(101L, SeedInference.MAX_SPAN + 1, 0,
                SeedTestSupport.BOX, SeedTestSupport.VEIN_ONLY, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, 100_000, SeedInference.MAX_OBSERVED);
        SeedInferenceResult wide = inference.infer(registry, tooWide, observations);
        assertEquals(SeedInferenceResult.Status.BUDGET_EXCEEDED, wide.status());
        assertTrue(wide.candidates().isEmpty());
        assertEquals(0, wide.testedCandidates());
        assertEquals(baseCalls, model.predictCalls);

        SeedInferenceRequest overCandidates = new SeedInferenceRequest(101L, SeedInference.MAX_CANDIDATES + 1, 0,
                SeedTestSupport.BOX, SeedTestSupport.VEIN_ONLY, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, SeedInference.MAX_CANDIDATES, SeedInference.MAX_OBSERVED);
        assertEquals(SeedInferenceResult.Status.BUDGET_EXCEEDED,
                inference.infer(registry, overCandidates, observations).status());
        assertEquals(baseCalls, model.predictCalls);

        SeedInferenceRequest tooFewObserved = new SeedInferenceRequest(101L, 1, 0, SeedTestSupport.BOX,
                SeedTestSupport.VEIN_ONLY, SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION,
                SeedInference.MAX_CANDIDATES, 1);
        assertEquals(SeedInferenceResult.Status.BUDGET_EXCEEDED,
                inference.infer(registry, tooFewObserved, observations).status());
        assertEquals(baseCalls, model.predictCalls);

        SeedInferenceRequest overflow = new SeedInferenceRequest(Long.MAX_VALUE, 2, 0, SeedTestSupport.BOX,
                SeedTestSupport.VEIN_ONLY, SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION,
                SeedInference.MAX_CANDIDATES, SeedInference.MAX_OBSERVED);
        SeedInferenceResult overflowResult = inference.infer(registry, overflow, observations);
        assertEquals(SeedInferenceResult.Status.BUDGET_EXCEEDED, overflowResult.status());
        assertTrue(overflowResult.candidates().isEmpty());
        assertEquals(baseCalls, model.predictCalls);
        assertThrows(IllegalArgumentException.class, () -> new SeedInferenceRequest(0, 0, 0,
                SeedTestSupport.BOX, SeedTestSupport.VEIN_ONLY, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, 1, 1));
    }

    @Test
    void serviceStoresCandidateSeedsPrivatelyAndAdoptsOnlyExplicitFreshSession() {
        SeedTestSupport.TestModel model = model();
        SeedModelRegistry registry = registry(model);
        SeedTestSupport.RecordingSink sink = new SeedTestSupport.RecordingSink();
        SeedToolService service = new SeedToolService(registry, new SeedTestSupport.RecordingPort(),
                new SeedDiagnostics(sink),
                (scope, dimension, box) -> SeedTestSupport.snapshot(observations(), List.of()));
        assertTrue(service.open("555", SeedTestSupport.SCOPE, 0));
        SeedSession original = service.activeSession().orElseThrow();
        SeedSessionId originalId = original.id();
        SeedInferenceRequest request = SeedTestSupport.inferenceRequest(103L, 2,
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION);

        SeedInferenceResult ambiguous = service.infer(request);
        assertEquals(SeedInferenceResult.Status.AMBIGUOUS, ambiguous.status());
        assertEquals(2, original.candidateCount());
        String first = ambiguous.candidates().get(0).candidateId();
        String second = ambiguous.candidates().get(1).candidateId();
        assertFalse(service.adopt("missing-candidate"));
        assertEquals(Optional.of(SeedDiagnostics.CODE_CANDIDATE_INVALID), service.lastReason());
        assertTrue(service.activeSession().isPresent());
        assertEquals(originalId, service.activeSession().orElseThrow().id());
        assertEquals(2, original.candidateCount(), "failed adopt leaves active session/candidates intact");

        SeedInferenceResult rerun = service.infer(request);
        assertEquals(SeedInferenceResult.Status.AMBIGUOUS, rerun.status());
        assertFalse(service.adopt(first), "a new inference replaces the previous candidate set");
        assertEquals(2, original.candidateCount());

        String chosen = rerun.candidates().get(1).candidateId();
        assertTrue(service.adopt(chosen), "explicit adopt of current candidate succeeds");
        assertFalse(original.isActive());
        assertEquals(0, original.candidateCount(), "old session candidates are cleared");
        SeedSession adopted = service.activeSession().orElseThrow();
        assertNotEquals(originalId, adopted.id());
        assertEquals(0, adopted.candidateCount());
        assertEquals(104L, adopted.inputForModel().seedValueForModel(),
                "rank 2 of the tie is canonical value 104 (ascending seed tie-break)");
        assertEquals(SeedTestSupport.SCOPE, adopted.scope());
        assertEquals(0, adopted.dimension());
        assertEquals(Optional.empty(), service.lastReason());
        assertFalse(service.adopt(second), "old candidate id cannot be adopted after new session");

        SeedInferenceResult noMatch = service.infer(SeedTestSupport.inferenceRequest(99L, 1,
                SeedTestSupport.MODEL_ID, SeedTestSupport.MODEL_VERSION));
        assertEquals(SeedInferenceResult.Status.NO_MATCH, noMatch.status());
        assertEquals(0, adopted.candidateCount(), "failed/no-result inference clears stale candidates");

        SeedToolService noSession = new SeedToolService(registry, new SeedTestSupport.RecordingPort(),
                new SeedDiagnostics(new SeedTestSupport.RecordingSink()),
                (scope, dimension, box) -> SeedTestSupport.snapshot(observations(), List.of()));
        SeedInferenceResult rejected = noSession.infer(request);
        assertEquals(SeedInferenceResult.Status.MODEL_UNAVAILABLE, rejected.status());
        assertEquals(Optional.of(SeedDiagnostics.CODE_SESSION_INVALID), noSession.lastReason());
        assertTrue(rejected.candidates().isEmpty());
    }

    private static List<Deposit> observations() {
        List<Deposit> observed = new ArrayList<>();
        observed.add(SeedTestSupport.measured("obs-iron", IRON, 1, 10L, 10L, IRON_BOX));
        observed.add(SeedTestSupport.measured("obs-copper", COPPER, 1, 10L, 10L, COPPER_BOX));
        observed.add(SeedTestSupport.inferred("unobserved-inferred", GOLD, 10L, GOLD_BOX));
        observed.add(SeedTestSupport.depleted("unobserved-depleted", GOLD, 10L, GOLD_BOX));
        observed.add(SeedTestSupport.predicted("unobserved-prediction", GOLD, SeedTestSupport.MODEL_ID,
                SeedTestSupport.MODEL_VERSION, "digest-test-model-1.0", GOLD_BOX));
        observed.add(SeedTestSupport.measured("out-of-box", GOLD, 1, 10L, 10L,
                ScanScope.at(new BlockPos(500, 10, 500))));
        return List.copyOf(observed);
    }

    private static Counts counts(SeedCandidate candidate) {
        return new Counts(candidate.hits(), candidate.misses(), candidate.pending());
    }

    private record Counts(int hits, int misses, int pending) {
    }
}
