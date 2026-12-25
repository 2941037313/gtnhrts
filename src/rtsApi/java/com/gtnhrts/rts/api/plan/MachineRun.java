package com.gtnhrts.rts.api.plan;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** C05 machine-run state with immutable claim/output maps. */
public record MachineRun(String runId, String stationId, String recipeRef, int batches, MachinePhase phase,
        List<PortClaim> claims, OutputOwner outputOwner, Map<String, Integer> expectedOutputs,
        Map<String, Integer> receivedOutputs, Map<String, Integer> receivedExtras, long startedTick) {
    public MachineRun {
        requireText(runId, "runId");
        requireText(stationId, "stationId");
        requireText(recipeRef, "recipeRef");
        if (batches < 0 || startedTick < 0) {
            throw new IllegalArgumentException("batches and startedTick must be >= 0");
        }
        Objects.requireNonNull(phase, "phase");
        claims = List.copyOf(Objects.requireNonNull(claims, "claims"));
        Objects.requireNonNull(outputOwner, "outputOwner");
        expectedOutputs = copyAmounts(expectedOutputs, "expectedOutputs");
        receivedOutputs = copyAmounts(receivedOutputs, "receivedOutputs");
        receivedExtras = copyAmounts(receivedExtras, "receivedExtras");
    }

    private static Map<String, Integer> copyAmounts(Map<String, Integer> source, String name) {
        Map<String, Integer> copy = Map.copyOf(Objects.requireNonNull(source, name));
        for (Map.Entry<String, Integer> entry : copy.entrySet()) {
            if (entry.getKey().isBlank() || entry.getValue() < 0) {
                throw new IllegalArgumentException(name + " keys must be non-blank and amounts >= 0");
            }
        }
        return copy;
    }

    private static void requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
