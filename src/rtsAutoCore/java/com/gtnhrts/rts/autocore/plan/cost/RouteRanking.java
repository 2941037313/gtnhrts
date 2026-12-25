package com.gtnhrts.rts.autocore.plan.cost;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import java.util.*;

/** Ranked feasible allowed candidates plus deterministic exclusion/pin diagnostics. */
public record RouteRanking(List<RouteCandidate> ordered, List<PlanDiagnostic> diagnostics) {
    public RouteRanking {
        if (ordered == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": ordered candidates required");
        List<RouteCandidate> copy = new ArrayList<>();
        for (RouteCandidate candidate : ordered) {
            if (candidate == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": null ordered candidate");
            if (!candidate.feasible())
                throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": ordered candidates must be feasible");
            copy.add(candidate);
        }
        ordered = Collections.unmodifiableList(copy);
        if (diagnostics == null) throw new IllegalArgumentException(CostCodes.UNSUPPORTED + ": diagnostics required");
        diagnostics = CostCodes.sorted(diagnostics);
    }
}
