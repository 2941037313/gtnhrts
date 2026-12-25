package com.gtnhrts.rts.automation.storage.lp;

import com.gtnhrts.rts.api.storage.Confidence;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable arrival evidence; only CONFIRMED/OBSERVED are accepted by the tracker. */
public record LpArrivalEvidence(String dedupId, long tick, long confirmedDelta, long currentObserved,
        long baselineObserved, Confidence confidence, boolean inventoryFull, List<String> evidenceRefs) {

    public LpArrivalEvidence {
        Objects.requireNonNull(dedupId, "dedupId");
        Objects.requireNonNull(confidence, "confidence");
        Objects.requireNonNull(evidenceRefs, "evidenceRefs");
        if (dedupId.isEmpty() || dedupId.length() > 128 || !printable(dedupId)) {
            throw new IllegalArgumentException("invalid dedupId");
        }
        if (tick < 0 || confirmedDelta < 0 || currentObserved < 0 || baselineObserved < 0) {
            throw new IllegalArgumentException("evidence values must be >= 0");
        }
        evidenceRefs = List.copyOf(evidenceRefs);
        if (evidenceRefs.isEmpty()) {
            throw new IllegalArgumentException("evidenceRefs must not be empty");
        }
        Set<String> seen = new HashSet<>();
        for (String ref : evidenceRefs) {
            if (ref == null || ref.isEmpty() || ref.length() > 256 || !printable(ref) || !seen.add(ref)) {
                throw new IllegalArgumentException("invalid or duplicate evidence ref");
            }
        }
    }

    private static boolean printable(String text) {
        return text.chars().noneMatch(c -> c < 0x20 || c == 0x7f);
    }
}
