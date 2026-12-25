package com.gtnhrts.rts.addons.crops.plan;

import com.gtnhrts.rts.addons.crops.model.CropSpeciesId;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * One field action in one speculative round. plannedOffspring/expectation are planning intents,
 * never probabilities or guarantees; waitFor is an observation gate token (growth/outcome/none).
 */
public record BreedingRound(int round, String fieldId, CropPlanAction action, List<CropPlantRef> parents,
        CropSpeciesId target, int plannedOffspring, String expectation, String waitFor,
        Set<CropUncertainty> uncertainties) {
    public BreedingRound {
        if (round < 1 || fieldId == null || fieldId.isBlank() || action == null || target == null) {
            throw new IllegalArgumentException("invalid breeding round");
        }
        parents = List.copyOf(Objects.requireNonNull(parents, "parents"));
        if (parents.isEmpty() || parents.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("round needs a parent reference");
        }
        if (plannedOffspring < 0 || plannedOffspring > 1_000_000 || expectation == null
                || expectation.isBlank() || expectation.length() > 160) {
            throw new IllegalArgumentException("invalid planned outcome");
        }
        if (!Set.of("growth", "outcome", "none").contains(waitFor)) {
            throw new IllegalArgumentException("invalid waitFor token");
        }
        Objects.requireNonNull(uncertainties, "uncertainties");
        uncertainties = Set.copyOf(uncertainties);
        if (uncertainties.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("null uncertainty");
        }
        if (expectation.matches(".*\\b(guarantee|guaranteed|certain|always)\\b.*")) {
            throw new IllegalArgumentException("planned expectation must not promise an outcome");
        }
    }
}
