package com.gtnhrts.rts.architect.mm.nativeplan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.build.MmGuide;
import com.gtnhrts.rts.architect.mm.guided.MmConfirmation;
import com.gtnhrts.rts.architect.mm.guided.MmMapping;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Read-only MM-native intent mapped from one P101 MmMapping; never an RTS BuildPlan mutation or receipt. */
public record MmNativePlan(String planId, String planHash, String placeMode, Set<MmNativeFeature> features,
        GridPos coordA, GridPos coordB, GridPos coordC, GridPos arraySpan, Transform transform, int dimension,
        long worldRevision, boolean requireReadback, List<MmConfirmation> confirmations, MmMapping mapping) {
    public MmNativePlan {
        Objects.requireNonNull(planId); Objects.requireNonNull(planHash); Objects.requireNonNull(placeMode);
        Objects.requireNonNull(coordA); Objects.requireNonNull(coordB); Objects.requireNonNull(coordC);
        Objects.requireNonNull(arraySpan); Objects.requireNonNull(transform); Objects.requireNonNull(mapping);
        features = Set.copyOf(Objects.requireNonNull(features)); confirmations = List.copyOf(Objects.requireNonNull(confirmations));
        if (planId.isEmpty() || planHash.isEmpty() || features.isEmpty() || confirmations.isEmpty()) throw new IllegalArgumentException("native plan requires identity, confirmed feature(s) and confirmations");
        if (!mapping.executable() || !planId.equals(mapping.planId()) || !planHash.equals(mapping.planHash()))
            throw new IllegalArgumentException("native plan needs a valid mapping of the same planId/planHash");
        if (worldRevision < 0) throw new IllegalArgumentException("worldRevision must be >= 0");
        if (!requireReadback) throw new IllegalArgumentException("native MM guidance always requires world readback");
    }
    public MmGuide guide() { return mapping.guide(); }
    public boolean hasFeature(MmNativeFeature feature) { return feature != null && features.contains(feature); }
}
