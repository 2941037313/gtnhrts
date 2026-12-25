package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

/** Canonical list/map ordering for P057/P064 assembly; never mutates input collections. */
public final class DeterministicOrder {
    private DeterministicOrder() { }
    /** Stages use the frozen tie-break identity (recipeId, index, stageId, null resource). */
    public static List<PlanStage> orderStages(List<PlanStage> stages) {
        if (stages == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": stages required");
        List<PlanStage> copy = new ArrayList<>();
        for (PlanStage stage : stages) {
            if (stage == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": null stage");
            copy.add(stage);
        }
        copy.sort((a, b) -> TieBreak.compare(a.recipeId(), a.index(), a.stageId(), null,
                b.recipeId(), b.index(), b.stageId(), null));
        return Collections.unmodifiableList(copy);
    }
    /** Edges use (fromStage, toStage, EdgeKind.ordinal, resource.canonical, amount). */
    public static List<PlanEdge> orderEdges(List<PlanEdge> edges) {
        if (edges == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": edges required");
        List<PlanEdge> copy = new ArrayList<>();
        for (PlanEdge edge : edges) {
            if (edge == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": null edge");
            copy.add(edge);
        }
        copy.sort(Comparator.comparingInt(PlanEdge::fromStage).thenComparingInt(PlanEdge::toStage)
                .thenComparingInt(e -> e.kind().ordinal())
                .thenComparing(e -> e.resource().canonical())
                .thenComparingInt(PlanEdge::amount));
        return Collections.unmodifiableList(copy);
    }
    public static Map<ResourceKey, Integer> canonicalMap(Map<ResourceKey, Integer> source) {
        if (source == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": map required");
        TreeMap<ResourceKey, Integer> sorted = new TreeMap<>(Comparator.comparing(ResourceKey::canonical));
        for (Map.Entry<ResourceKey, Integer> e : source.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() < 0)
                throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": invalid resource amount");
            sorted.put(e.getKey(), e.getValue());
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }
}
