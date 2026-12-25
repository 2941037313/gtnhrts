package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.build.CellAction;
import java.util.List;
import java.util.Objects;

/** Immutable per-target-cell decision with structured reasons and structured changed fields. */
public record CellDiff(CellKey key, int copyIndex, GridPos local, GridPos sourceLocal, String targetBlockId,
        int targetMeta, List<StructureRole> roles, DiffStatus status, CellAction action, List<DiffReason> reasons,
        List<String> changedFields, String siteBlockId, int siteMeta, boolean needsMaterial, boolean inRemovals) {
    public CellDiff {
        Objects.requireNonNull(key); Objects.requireNonNull(local); Objects.requireNonNull(sourceLocal);
        Objects.requireNonNull(targetBlockId); roles = List.copyOf(roles); Objects.requireNonNull(status);
        reasons = List.copyOf(reasons); changedFields = List.copyOf(changedFields); siteBlockId = siteBlockId == null ? "" : siteBlockId;
    }
}
