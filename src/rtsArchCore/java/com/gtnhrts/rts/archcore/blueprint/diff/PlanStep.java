package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.StructureRole;
import com.gtnhrts.rts.api.build.CellAction;
import java.util.List;
import java.util.Objects;

/** One deterministic planned action; dependencies are earlier steps at supporting cells. */
public record PlanStep(int order, CellKey key, int copyIndex, GridPos local, CellAction action,
        String blockId, int meta, List<StructureRole> roles, int phase, List<CellKey> dependencies) {
    public PlanStep {
        if(order<1) throw new IllegalArgumentException("order must be >=1");
        Objects.requireNonNull(key); Objects.requireNonNull(local); Objects.requireNonNull(action); Objects.requireNonNull(blockId);
        roles=List.copyOf(roles); dependencies=List.copyOf(dependencies);
    }
}
