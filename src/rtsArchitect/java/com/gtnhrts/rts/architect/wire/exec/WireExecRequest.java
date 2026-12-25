package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;

/** Strictly decoded wiring execution request bound to an opening world revision. */
public record WireExecRequest(WiringSpec spec, List<GridPos> via, String materialSource, long expectedRevision) {
    public WireExecRequest {
        Objects.requireNonNull(spec, "spec");
        via = List.copyOf(Objects.requireNonNull(via, "via"));
        materialSource = materialSource == null ? "" : materialSource;
        if (expectedRevision < 0) throw new IllegalArgumentException("expectedRevision");
    }
}
