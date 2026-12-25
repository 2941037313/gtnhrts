package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Deterministic order; invalid exposes no nodes. Demolition truncation requires explicit confirmation. */
public record DependencyOrder(List<DependencyNode> ordered, List<Set<GridPos>> atomicGroups, boolean valid,
        boolean truncated, boolean requiresConfirmation, List<GridPos> truncatedCells, String code, String messageKey) {
    public DependencyOrder {
        ordered=List.copyOf(Objects.requireNonNull(ordered));
        List<Set<GridPos>> groups=new java.util.ArrayList<>(); if(atomicGroups!=null)for(Set<GridPos> g:atomicGroups)groups.add(Set.copyOf(g));
        atomicGroups=List.copyOf(groups); truncatedCells=List.copyOf(truncatedCells);
        code=code==null?"":code; messageKey=messageKey==null?"":messageKey;
        if(!valid && !ordered.isEmpty())throw new IllegalArgumentException("invalid dependency order cannot expose nodes");
    }
    public List<DependencyNode> nodes() { return ordered; }
}
