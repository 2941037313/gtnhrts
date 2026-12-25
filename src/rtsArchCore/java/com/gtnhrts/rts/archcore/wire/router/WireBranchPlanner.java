package com.gtnhrts.rts.archcore.wire.router;

import com.gtnhrts.rts.api.wire.WiringSpec;
import com.gtnhrts.rts.api.wire.WiringFamily;
import com.gtnhrts.rts.archcore.wire.model.WireFamilyRules;
import java.util.Optional;

/** Multi-endpoint eligibility and tree-attach oracle; actual tree search is driven by planner. */
public final class WireBranchPlanner {
    private WireBranchPlanner() {
    }

    public static Optional<WireFailure> eligibility(WiringSpec spec) {
        if (spec.endpoints().size() <= 2) {
            return Optional.empty();
        }
        if (!WireFamilyRules.supportsJunction(spec.family())) {
            return Optional.of(new WireFailure(WireFailure.CODE_UNSUPPORTED, spec.endpoints().get(0).pos(),
                    "junction-unsupported"));
        }
        if (!spec.junctionAllowed()) {
            return Optional.of(new WireFailure(WireFailure.CODE_NO_ROUTE, spec.endpoints().get(0).pos(),
                    "junction-required"));
        }
        return Optional.empty();
    }

    public static boolean isBranchEndpoint(WiringSpec spec, int endpointIndex) {
        return endpointIndex > 0 && endpointIndex < spec.endpoints().size();
    }
}
