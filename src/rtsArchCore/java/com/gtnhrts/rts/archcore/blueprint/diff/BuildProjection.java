package com.gtnhrts.rts.archcore.blueprint.diff;

import com.gtnhrts.rts.api.build.ProjectionState;
import com.gtnhrts.rts.api.build.ProjectionStatus;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only projection. No inventory/availability input exists in P081, so required items are
 * reported missing (conservative); P087 may replace availability/missing with live evidence.
 */
public record BuildProjection(String planId, Map<CellKey,ProjectionStatus> cells,
        Map<ItemKey,Integer> required, Map<ItemKey,Integer> missing, List<CellKey> blocked, boolean stale) {
    public BuildProjection {
        if(planId==null||planId.isEmpty()) throw new IllegalArgumentException("planId");
        cells=Collections.unmodifiableMap(new LinkedHashMap<>(cells)); required=Collections.unmodifiableMap(new LinkedHashMap<>(required));
        missing=Collections.unmodifiableMap(new LinkedHashMap<>(missing)); blocked=List.copyOf(blocked);
    }
    /** Bridges to existing P006 ProjectionState for P087; single site dimension means GridPos keys are unambiguous. */
    public ProjectionState toApiProjection() {
        LinkedHashMap<GridPos,ProjectionStatus> byPos=new LinkedHashMap<>(); for(Map.Entry<CellKey,ProjectionStatus> e:cells.entrySet()) byPos.put(e.getKey().pos(),e.getValue());
        List<GridPos> blockedPos=new ArrayList<>(); for(CellKey k:blocked) blockedPos.add(k.pos());
        return new ProjectionState(planId,byPos,required,Map.of(),missing,blockedPos,stale);
    }
}
