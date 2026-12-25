package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.plan.EdgeKind;
import com.gtnhrts.rts.api.plan.PlanEdge;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/** Deterministic edge merge/sort; duplicate resource flows are summed, never double counted. */
public final class EdgeBuilder {

    private static final Comparator<PlanEdge> ORDER = Comparator
            .comparingInt(PlanEdge::fromStage)
            .thenComparingInt(PlanEdge::toStage)
            .thenComparingInt(edge -> edge.kind().ordinal())
            .thenComparing(edge -> edge.resource().canonical())
            .thenComparingInt(PlanEdge::amount);

    private EdgeBuilder() {
    }

    public static PlanEdge material(int fromStage, int toStage, ResourceKey resource, int amount) {
        return new PlanEdge(fromStage, toStage, resource, amount, EdgeKind.MATERIAL);
    }

    public static PlanEdge chain(int fromStage, int toStage, ResourceKey resource, int amount,
            BatchChain chain) {
        Objects.requireNonNull(chain, "chain");
        EdgeKind kind = chain.sharedPort() ? EdgeKind.SHARED_PORT : EdgeKind.BATCH_SEQUENCE;
        return new PlanEdge(fromStage, toStage, resource, amount, kind);
    }

    public static List<PlanEdge> normalize(Collection<PlanEdge> edges) {
        Objects.requireNonNull(edges, "edges");
        LinkedHashMap<String, PlanEdge> merged = new LinkedHashMap<>();
        for (PlanEdge edge : edges) {
            Objects.requireNonNull(edge, "edge");
            String key = edge.fromStage() + "|" + edge.toStage() + "|" + edge.kind().ordinal()
                    + "|" + edge.resource().canonical();
            PlanEdge previous = merged.get(key);
            if (previous == null) {
                merged.put(key, edge);
            } else {
                long total = (long) previous.amount() + edge.amount();
                if (total > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("edge amount overflow");
                }
                merged.put(key, new PlanEdge(previous.fromStage(), previous.toStage(),
                        previous.resource(), (int) total, previous.kind()));
            }
        }
        List<PlanEdge> result = new ArrayList<>(merged.values());
        result.sort(ORDER);
        return Collections.unmodifiableList(result);
    }
}
