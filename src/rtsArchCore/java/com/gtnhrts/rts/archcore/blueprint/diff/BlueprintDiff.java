package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.archcore.blueprint.transform.ArrayLayout;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Complete immutable diff output bundle; complete=false/budget.exceeded marks partial results. */
public record BlueprintDiff(ArrayLayout layout, Map<CellKey,CellDiff> cells, DiffSummary summary,
        MaterialBill materials, List<CellDiff> removals, List<CellKey> unknown, List<CellKey> blocked,
        List<BlueprintIssue> issues, DiffBudget budget, PlacementPlan plan, BuildProjection projection,
        boolean complete) {
    public BlueprintDiff {
        Objects.requireNonNull(layout); cells=Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(cells)));
        Objects.requireNonNull(summary); Objects.requireNonNull(materials); removals=List.copyOf(removals);
        unknown=List.copyOf(unknown); blocked=List.copyOf(blocked); issues=List.copyOf(issues); Objects.requireNonNull(budget);
        Objects.requireNonNull(plan); Objects.requireNonNull(projection);
    }
}
