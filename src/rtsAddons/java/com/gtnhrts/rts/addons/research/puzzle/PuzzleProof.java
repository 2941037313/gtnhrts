package com.gtnhrts.rts.addons.research.puzzle;

import java.util.List;
import java.util.Objects;

/**
 * Machine-readable reason. facts are stable tokens (e.g. "models=3", "cellSafety=all-models");
 * proof.exhaustive=true means every case in its stated domain was checked, never sampling.
 */
public record PuzzleProof(PuzzleProofKind kind, List<String> facts, boolean exhaustive, boolean unique) {
    public PuzzleProof {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(facts, "facts");
        if (facts.isEmpty()) throw new IllegalArgumentException("a proof needs at least one fact");
        for (String fact : facts) {
            if (fact == null || fact.isBlank()) throw new IllegalArgumentException("blank proof fact");
        }
        facts = List.copyOf(facts);
    }

    public static PuzzleProof of(PuzzleProofKind kind, boolean exhaustive, boolean unique, String... facts) {
        return new PuzzleProof(kind, List.of(facts), exhaustive, unique);
    }
}
