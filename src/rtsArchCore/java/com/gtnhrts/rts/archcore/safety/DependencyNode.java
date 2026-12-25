package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import java.util.Objects;
import java.util.Set;

/** One dependency node; dependsOn references other nodes' cells (build prerequisites). */
public record DependencyNode(GridPos cell, StructureRole role, int phase, Set<GridPos> dependsOn) {
    public DependencyNode {
        Objects.requireNonNull(cell); Objects.requireNonNull(role); dependsOn=Set.copyOf(Objects.requireNonNull(dependsOn));
        if(phase<0)throw new IllegalArgumentException("phase must be >= 0");
    }
}
