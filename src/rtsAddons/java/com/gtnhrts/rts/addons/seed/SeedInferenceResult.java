package com.gtnhrts.rts.addons.seed;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Result of a bounded inference run. Failure statuses carry no candidates. Candidate records
 * expose only an opaque id and hit/miss/pending counts.
 */
public record SeedInferenceResult(
        Status status,
        List<SeedCandidate> candidates,
        int testedCandidates,
        int observedSamples) {

    public enum Status {
        UNIQUE,
        AMBIGUOUS,
        NO_MATCH,
        BUDGET_EXCEEDED,
        MODEL_UNAVAILABLE
    }

    public SeedInferenceResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(candidates, "candidates");
        List<SeedCandidate> copy = new ArrayList<>(candidates.size());
        Set<String> ids = new HashSet<>();
        Set<Integer> ranks = new HashSet<>();
        for (SeedCandidate candidate : candidates) {
            Objects.requireNonNull(candidate, "candidate");
            if (!ids.add(candidate.candidateId()) || !ranks.add(candidate.rank())) {
                throw new IllegalArgumentException("candidate ids and ranks must be unique");
            }
            copy.add(candidate);
        }
        copy.sort(Comparator.comparingInt(SeedCandidate::rank));
        for (int index = 0; index < copy.size(); index++) {
            if (copy.get(index).rank() != index + 1) {
                throw new IllegalArgumentException("candidate ranks must be consecutive from 1");
            }
        }
        if (status != Status.UNIQUE && status != Status.AMBIGUOUS && !copy.isEmpty()) {
            throw new IllegalArgumentException("failure/no-match status cannot carry candidates");
        }
        if ((status == Status.UNIQUE || status == Status.AMBIGUOUS) && copy.isEmpty()) {
            throw new IllegalArgumentException("successful inference needs at least one candidate");
        }
        if (testedCandidates < 0 || observedSamples < 0) {
            throw new IllegalArgumentException("counters must be >= 0");
        }
        candidates = List.copyOf(copy);
    }

    /** Failure result with zero candidates; safe to expose without a session. */
    public static SeedInferenceResult failed(Status status, int testedCandidates, int observedSamples) {
        if (status != Status.NO_MATCH && status != Status.BUDGET_EXCEEDED
                && status != Status.MODEL_UNAVAILABLE) {
            throw new IllegalArgumentException("only non-success statuses may be created without candidates");
        }
        return new SeedInferenceResult(status, List.of(), testedCandidates, observedSamples);
    }

    public Optional<SeedCandidate> candidate(String candidateId) {
        if (candidateId == null) {
            return Optional.empty();
        }
        for (SeedCandidate candidate : candidates) {
            if (candidate.candidateId().equals(candidateId)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }
}
