package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.machine.Station;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.recipe.Recipe;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Selection among already-eligible stations; default is tier ascending then StationId. */
@FunctionalInterface
public interface StationSelector {

    Optional<Station> select(List<Station> candidates, Recipe recipe, PlanPolicy policy);

    static StationSelector defaults() {
        return (candidates, recipe, policy) -> {
            Objects.requireNonNull(candidates, "candidates");
            Objects.requireNonNull(recipe, "recipe");
            Objects.requireNonNull(policy, "policy");
            List<Station> eligible = new ArrayList<>();
            for (Station station : candidates) {
                Objects.requireNonNull(station, "station");
                if (StationEligibility.assess(station, recipe, policy).eligible()) {
                    eligible.add(station);
                }
            }
            eligible.sort(Comparator.comparingInt((Station station) -> station.capability().tier())
                    .thenComparing(station -> station.id().value()));
            return eligible.isEmpty() ? Optional.empty() : Optional.of(eligible.get(0));
        };
    }
}
