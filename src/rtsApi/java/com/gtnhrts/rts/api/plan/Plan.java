package com.gtnhrts.rts.api.plan;

import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable planning result; only READY carries stages and only NO_SOLUTION carries shortages. */
public record Plan(
        PlanId id,
        long generation,
        long worldRevision,
        PlanStatus status,
        Goal goal,
        String inputHash,
        String policyHash,
        String planHash,
        PlanId previewOf,
        List<PlanStage> stages,
        List<PlanEdge> edges,
        Map<ResourceKey, Integer> baseResourcesUsed,
        List<ShortageProof> shortages,
        List<PlanDiagnostic> diagnostics,
        long nodesVisited,
        long elapsedMillis) {

    public Plan {
        Objects.requireNonNull(id, "id");
        requireNonNegative(generation, "generation");
        requireNonNegative(worldRevision, "worldRevision");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(goal, "goal");
        Objects.requireNonNull(inputHash, "inputHash");
        Objects.requireNonNull(policyHash, "policyHash");
        Objects.requireNonNull(planHash, "planHash");
        stages = List.copyOf(Objects.requireNonNull(stages, "stages"));
        edges = List.copyOf(Objects.requireNonNull(edges, "edges"));
        baseResourcesUsed = copyAmounts(baseResourcesUsed);
        shortages = List.copyOf(Objects.requireNonNull(shortages, "shortages"));
        diagnostics = List.copyOf(Objects.requireNonNull(diagnostics, "diagnostics"));
        requireNonNegative(nodesVisited, "nodesVisited");
        requireNonNegative(elapsedMillis, "elapsedMillis");
        if (status != PlanStatus.READY && !stages.isEmpty()) {
            throw new IllegalArgumentException("only READY plans may contain stages");
        }
        if (status != PlanStatus.NO_SOLUTION && !shortages.isEmpty()) {
            throw new IllegalArgumentException("only NO_SOLUTION plans may contain shortages");
        }
    }

    private static Map<ResourceKey, Integer> copyAmounts(Map<ResourceKey, Integer> source) {
        Objects.requireNonNull(source, "baseResourcesUsed");
        LinkedHashMap<ResourceKey, Integer> copy = new LinkedHashMap<>();
        for (Map.Entry<ResourceKey, Integer> entry : source.entrySet()) {
            ResourceKey key = Objects.requireNonNull(entry.getKey(), "base resource key");
            Integer amount = Objects.requireNonNull(entry.getValue(), "base resource amount");
            if (amount < 0) {
                throw new IllegalArgumentException("baseResourcesUsed amounts must be >= 0");
            }
            copy.put(key, amount);
        }
        return Collections.unmodifiableMap(copy);
    }

    private static void requireNonNegative(long value, String name) {
        if (value < 0) {
            throw new IllegalArgumentException(name + " must be >= 0");
        }
    }
}
