package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.exploration.Deposit;
import com.gtnhrts.rts.api.exploration.DepositKind;
import com.gtnhrts.rts.api.exploration.EvidenceGrade;
import com.gtnhrts.rts.api.exploration.ScanScope;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded, deterministic (apart from opaque random candidate ids) seed inference against
 * observed MEASURED deposits. PREDICTED/INFERRED/DEPLETED/UNKNOWN records are never used as
 * observations. Candidate seeds live only in the returned package-private draft mapping.
 *
 * <p>For one candidate, a predicted deposit is a hit when it matches at least one observed
 * deposit (same kind and primary key, intersecting inclusive bounds). {@code hits} is the
 * number of observed samples explained by the candidate, {@code misses} the candidate
 * predictions matching no observation, and {@code pending} the observed samples no candidate
 * prediction explains. Candidates are ranked by hits desc, misses asc, then seed value asc.
 * A sole top score gives UNIQUE; a tie on hits and misses gives AMBIGUOUS.</p>
 */
public final class SeedInference {

    public static final int MAX_SPAN = SeedInferenceRequest.MAX_SPAN;
    public static final int MAX_CANDIDATES = SeedInferenceRequest.MAX_CANDIDATES;
    public static final int MAX_OBSERVED = SeedInferenceRequest.MAX_OBSERVED;

    /** Package-private result plus the temporary id-to-seed mapping for explicit adoption. */
    public static final class Draft {
        private final SeedInferenceResult result;
        private final Map<String, SeedInput> candidateInputs;

        private Draft(SeedInferenceResult result, Map<String, SeedInput> candidateInputs) {
            this.result = result;
            this.candidateInputs = Collections.unmodifiableMap(new LinkedHashMap<>(candidateInputs));
        }

        public SeedInferenceResult result() {
            return result;
        }

        Map<String, SeedInput> candidateInputs() {
            return candidateInputs;
        }
    }

    /** Public pure inference entry; returns no seed material. */
    public SeedInferenceResult infer(SeedModelRegistry registry, SeedInferenceRequest request,
            List<Deposit> observations) {
        return inferDraft(registry, request, observations).result();
    }

    /** Service/package entry that retains temporary candidate seeds for explicit adopt only. */
    Draft inferDraft(SeedModelRegistry registry, SeedInferenceRequest request, List<Deposit> observations) {
        Objects.requireNonNull(registry, "registry");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(observations, "observations");
        List<Deposit> observed = eligibleObservations(request, observations);
        int observedCount = observed.size();
        if (request.maxCandidates() > MAX_CANDIDATES || request.maxObserved() > MAX_OBSERVED
                || request.span() > MAX_SPAN || request.span() > request.maxCandidates()
                || observedCount > request.maxObserved()) {
            return unavailableResult(SeedInferenceResult.Status.BUDGET_EXCEEDED, 0, observedCount);
        }
        long end;
        try {
            end = Math.addExact(request.rangeStart(), (long) request.span() - 1L);
        } catch (ArithmeticException overflow) {
            return unavailableResult(SeedInferenceResult.Status.BUDGET_EXCEEDED, 0, observedCount);
        }
        if (end == Long.MIN_VALUE && request.rangeStart() > end) {
            return unavailableResult(SeedInferenceResult.Status.BUDGET_EXCEEDED, 0, observedCount);
        }
        SeedModel model = registry.find(request.modelId(), request.modelVersion()).orElse(null);
        if (model == null) {
            return unavailableResult(SeedInferenceResult.Status.MODEL_UNAVAILABLE, 0, observedCount);
        }
        if (observedCount == 0) {
            return unavailableResult(SeedInferenceResult.Status.NO_MATCH, 0, 0);
        }
        SeedModel.PredictionContext context = new SeedModel.PredictionContext(registry.gameVersion(),
                registry.gtnhVersion(), request.dimension(), request.box(), request.kinds(),
                SeedPredictor.MAX_DEPOSITS);
        List<RawCandidate> rawCandidates = new ArrayList<>();
        for (int offset = 0; offset < request.span(); offset++) {
            long seedValue = request.rangeStart() + (long) offset;
            SeedInput candidateInput = new SeedInput(seedValue);
            List<SeedModel.Prediction> raw;
            try {
                raw = model.predict(candidateInput, context);
            } catch (RuntimeException modelFailure) {
                return unavailableResult(SeedInferenceResult.Status.MODEL_UNAVAILABLE, offset, observedCount);
            }
            if (raw == null) {
                return unavailableResult(SeedInferenceResult.Status.MODEL_UNAVAILABLE, offset, observedCount);
            }
            List<SeedModel.Prediction> normalized;
            try {
                normalized = SeedPredictor.normalizePredictions(raw, request.box(), request.kinds(),
                        SeedPredictor.MAX_DEPOSITS);
            } catch (SeedPredictor.Failure failure) {
                SeedInferenceResult.Status status = SeedDiagnostics.CODE_BUDGET_EXCEEDED
                        .equals(failure.reasonCode()) ? SeedInferenceResult.Status.BUDGET_EXCEEDED
                        : SeedInferenceResult.Status.MODEL_UNAVAILABLE;
                return unavailableResult(status, offset + 1, observedCount);
            }
            int hits = 0;
            for (Deposit sample : observed) {
                for (SeedModel.Prediction prediction : normalized) {
                    if (matches(prediction, sample)) {
                        hits++;
                        break;
                    }
                }
            }
            int misses = 0;
            for (SeedModel.Prediction prediction : normalized) {
                boolean hit = false;
                for (Deposit sample : observed) {
                    if (matches(prediction, sample)) {
                        hit = true;
                        break;
                    }
                }
                if (!hit) {
                    misses++;
                }
            }
            int pending = observedCount - hits;
            if (hits >= 1) {
                rawCandidates.add(new RawCandidate(seedValue, hits, misses, pending));
            }
        }
        if (rawCandidates.isEmpty()) {
            return unavailableResult(SeedInferenceResult.Status.NO_MATCH, request.span(), observedCount);
        }
        rawCandidates.sort(Comparator.comparingInt(RawCandidate::hits).reversed()
                .thenComparingInt(RawCandidate::misses).thenComparingLong(RawCandidate::seedValue));
        RawCandidate top = rawCandidates.get(0);
        long tiedTop = rawCandidates.stream()
                .filter(candidate -> candidate.hits() == top.hits() && candidate.misses() == top.misses())
                .count();
        SeedInferenceResult.Status status = tiedTop == 1L ? SeedInferenceResult.Status.UNIQUE
                : SeedInferenceResult.Status.AMBIGUOUS;
        List<SeedCandidate> publicCandidates = new ArrayList<>(rawCandidates.size());
        Map<String, SeedInput> candidateInputs = new LinkedHashMap<>();
        for (int index = 0; index < rawCandidates.size(); index++) {
            RawCandidate candidate = rawCandidates.get(index);
            String id = "cand-" + UUID.randomUUID();
            publicCandidates.add(new SeedCandidate(id, candidate.hits(), candidate.misses(),
                    candidate.pending(), index + 1));
            candidateInputs.put(id, new SeedInput(candidate.seedValue()));
        }
        SeedInferenceResult result = new SeedInferenceResult(status, publicCandidates, request.span(),
                observedCount);
        return new Draft(result, candidateInputs);
    }

    private static Draft unavailableResult(SeedInferenceResult.Status status, int tested, int observed) {
        return new Draft(SeedInferenceResult.failed(status, tested, observed), Map.of());
    }

    private static List<Deposit> eligibleObservations(SeedInferenceRequest request,
            List<Deposit> observations) {
        List<Deposit> eligible = new ArrayList<>();
        for (Deposit deposit : observations) {
            if (deposit == null || deposit.grade() != EvidenceGrade.MEASURED
                    || deposit.dimension() != request.dimension()
                    || !request.kinds().contains(deposit.kind())
                    || !deposit.bounds().intersects(request.box())) {
                continue;
            }
            eligible.add(deposit);
        }
        return List.copyOf(eligible);
    }

    private static boolean matches(SeedModel.Prediction prediction, Deposit observed) {
        return prediction.kind() == observed.kind()
                && prediction.primaryKey().equals(observed.primaryKey())
                && prediction.bounds().intersects(observed.bounds());
    }

    private record RawCandidate(long seedValue, int hits, int misses, int pending) {
    }
}
