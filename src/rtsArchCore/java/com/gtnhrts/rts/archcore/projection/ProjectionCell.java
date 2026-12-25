package com.gtnhrts.rts.archcore.projection;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;

/** Immutable derived cell; expected fields are copied from the authoritative PlacementCell. */
public record ProjectionCell(GridPos target, GridPos sourceLocal, int copyIndex, int stepIndex,
        BuildStepKind stepKind, CellAction action, String expectedBlockId, int expectedMeta,
        Map<String, String> expectedConfig, StructureRole role, String group, ProjectionStatus status,
        ProjectionReason reason, String code, String detail) {
    public ProjectionCell {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(sourceLocal, "sourceLocal");
        if (copyIndex < 0 || stepIndex < 0) throw new IllegalArgumentException("negative copy/step index");
        Objects.requireNonNull(stepKind, "stepKind");
        Objects.requireNonNull(action, "action");
        if (expectedBlockId == null) throw new IllegalArgumentException("expectedBlockId required");
        TreeMap<String, String> config = new TreeMap<>();
        for (Map.Entry<String, String> e : Objects.requireNonNull(expectedConfig, "expectedConfig").entrySet()) {
            if (e.getKey() == null || e.getValue() == null) throw new IllegalArgumentException("null config entry");
            config.put(e.getKey(), e.getValue());
        }
        expectedConfig = Collections.unmodifiableMap(config);
        Objects.requireNonNull(role, "role");
        group = group == null ? "" : group;
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(reason, "reason");
        if (code == null || detail == null) throw new IllegalArgumentException("code/detail must be non-null");
    }
    public boolean actionable() { return status == ProjectionStatus.PLACEABLE; }
    public boolean terminalMatched() { return status == ProjectionStatus.ALREADY_MATCHED; }
}
