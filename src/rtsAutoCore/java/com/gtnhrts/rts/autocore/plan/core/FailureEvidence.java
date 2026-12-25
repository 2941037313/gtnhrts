package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Factual shortage evidence handed to P063 for final ShortageProof classification. */
public record FailureEvidence(
        ResourceKey resource,
        int required,
        int available,
        int depth,
        int stageIndex,
        List<RouteRejectionReason> routeRejects,
        List<AltAttempt> alternatives,
        List<StationReject> stationRejects,
        boolean quantumBlocked,
        int quantum,
        List<String> steps) {

    public FailureEvidence {
        Objects.requireNonNull(resource, "resource");
        if (required < 0 || available < 0 || depth < 0 || stageIndex < -1 || quantum < 0) {
            throw new IllegalArgumentException("failure amounts/depth/stage/quantum invalid");
        }
        List<RouteRejectionReason> rejects = new ArrayList<>();
        for (RouteRejectionReason reason : Objects.requireNonNull(routeRejects, "routeRejects")) {
            rejects.add(Objects.requireNonNull(reason, "route rejection"));
        }
        rejects.sort(Comparator.comparingInt(Enum::ordinal));
        routeRejects = List.copyOf(rejects);
        List<AltAttempt> alts = new ArrayList<>();
        for (AltAttempt attempt : Objects.requireNonNull(alternatives, "alternatives")) {
            alts.add(Objects.requireNonNull(attempt, "alternative"));
        }
        alts.sort(Comparator.comparing((AltAttempt a) -> a.resource().canonical())
                .thenComparingInt(AltAttempt::required).thenComparing(AltAttempt::reason));
        alternatives = List.copyOf(alts);
        List<StationReject> rejectsStation = new ArrayList<>();
        for (StationReject reject : Objects.requireNonNull(stationRejects, "stationRejects")) {
            rejectsStation.add(Objects.requireNonNull(reject, "station rejection"));
        }
        rejectsStation.sort(Comparator.comparing(StationReject::field)
                .thenComparing(reject -> reject.stationId().value()));
        stationRejects = List.copyOf(rejectsStation);
        List<String> stepCopy = new ArrayList<>();
        for (String step : Objects.requireNonNull(steps, "steps")) {
            String value = Objects.requireNonNull(step, "step");
            if (value.isBlank()) {
                throw new IllegalArgumentException("step must not be blank");
            }
            stepCopy.add(value);
        }
        steps = List.copyOf(stepCopy);
    }
}
