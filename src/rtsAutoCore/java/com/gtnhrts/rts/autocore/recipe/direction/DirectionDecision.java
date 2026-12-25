package com.gtnhrts.rts.autocore.recipe.direction;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.resource.ResourceKey;
import java.util.*;

public record DirectionDecision(ResourceKey targetKey, List<RouteOption> eligible,
        List<RouteRejection> rejected, List<PlanDiagnostic> diagnostics) {
    public DirectionDecision {
        if (targetKey == null) throw new IllegalArgumentException("targetKey must not be null");
        if (eligible == null) throw new IllegalArgumentException("eligible must not be null");
        if (rejected == null) throw new IllegalArgumentException("rejected must not be null");
        if (diagnostics == null) throw new IllegalArgumentException("diagnostics must not be null");
        List<RouteOption> options = new ArrayList<>();
        for (RouteOption option : eligible) {
            if (option == null) throw new IllegalArgumentException("eligible option must not be null");
            options.add(option);
        }
        options.sort(Comparator.comparing((RouteOption o) -> o.recipe().id().canonical())
                .thenComparing(RouteOption::kind).thenComparing(RouteOption::pinned)
                .thenComparing(RouteOption::probabilistic));
        List<RouteRejection> rejections = new ArrayList<>();
        for (RouteRejection rejection : rejected) {
            if (rejection == null) throw new IllegalArgumentException("rejected item must not be null");
            rejections.add(rejection);
        }
        rejections.sort(Comparator.comparing((RouteRejection r) -> r.recipeId().canonical())
                .thenComparing(RouteRejection::reason));
        List<PlanDiagnostic> diags = new ArrayList<>();
        for (PlanDiagnostic diagnostic : diagnostics) {
            if (diagnostic == null) throw new IllegalArgumentException("diagnostic must not be null");
            diags.add(diagnostic);
        }
        diags.sort(DirectionDiagnostics::compareDiagnostic);
        eligible = List.copyOf(options);
        rejected = List.copyOf(rejections);
        diagnostics = List.copyOf(diags);
    }
}
