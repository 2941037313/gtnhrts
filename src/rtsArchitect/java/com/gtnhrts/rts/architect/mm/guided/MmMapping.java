package com.gtnhrts.rts.architect.mm.guided;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Transform;
import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.build.MmGuide;
import com.gtnhrts.rts.api.build.MmState;
import java.util.List;
import java.util.Objects;

/** Immutable read-only mapping result; an invalid mapping exposes no executable MmGuide. */
public record MmMapping(BuildPlan plan, MmState mmState, String placeMode, GridPos coordA, GridPos coordB,
        GridPos coordC, GridPos arraySpan, Transform transform, int sourceDimension, int targetDimension,
        long worldRevision, List<MmConfirmation> confirmations, MmGuide guide, List<MmMappingIssue> issues,
        boolean valid) {
    public MmMapping {
        Objects.requireNonNull(plan); confirmations = List.copyOf(Objects.requireNonNull(confirmations));
        issues = List.copyOf(Objects.requireNonNull(issues));
        if (valid && (guide == null || !issues.isEmpty())) throw new IllegalArgumentException("valid mapping requires guide and no issues");
        if (!valid && guide != null) throw new IllegalArgumentException("invalid mapping cannot expose executable guide");
    }
    public String planId() { return plan.planId(); }
    public String planHash() { return plan.planHash(); }
    public boolean executable() { return valid && guide != null; }
    /** Attach a blocking owner/session precondition without ever exposing the previous guide. */
    public MmMapping withIssue(String code, String detail) {
        List<MmMappingIssue> next = new java.util.ArrayList<>(issues);
        next.add(MmMappingIssue.of(code, detail, null));
        return new MmMapping(plan, mmState, placeMode, coordA, coordB, coordC, arraySpan, transform,
                sourceDimension, targetDimension, worldRevision, confirmations, null, next, false);
    }
}
