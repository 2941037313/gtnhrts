package com.gtnhrts.rts.archcore.structure;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.FormationIssue;
import java.util.*;

/** Read-only evidence keyed by 0-based template-local position; worldPos is retained for every observed cell. */
public record FormationEvidence(String templateId, boolean chunksLoaded,
        Map<GridPos, ObservedCell> cells, ControllerFacts controller, boolean orientationValid,
        List<FormationIssue> scanIssues, GridPos controllerWorld, long worldRevision, long observedAtTick) {
    public record ObservedCell(CellObservation observation, GridPos worldPos) {
        public ObservedCell {
            Objects.requireNonNull(observation, "observation");
            Objects.requireNonNull(worldPos, "worldPos");
        }
    }
    public FormationEvidence {
        templateId = templateId == null ? "" : templateId;
        TreesMapHolder.check(cells);
        TreeMap<GridPos, ObservedCell> copy = new TreeMap<>(Comparator.comparingInt(GridPos::x)
                .thenComparingInt(GridPos::y).thenComparingInt(GridPos::z));
        for (Map.Entry<GridPos, ObservedCell> e : Objects.requireNonNull(cells, "cells").entrySet()) {
            if (e.getKey() == null || e.getValue() == null) throw new IllegalArgumentException("null evidence cell");
            copy.put(e.getKey(), e.getValue());
        }
        cells = Collections.unmodifiableMap(copy);
        Objects.requireNonNull(controller, "controller");
        scanIssues = List.copyOf(Objects.requireNonNull(scanIssues, "scanIssues"));
        Objects.requireNonNull(controllerWorld, "controllerWorld");
        if (worldRevision < 0 || observedAtTick < 0) throw new IllegalArgumentException("negative revision/tick");
    }
    private static final class TreesMapHolder { static void check(Map<?, ?> map) { Objects.requireNonNull(map, "cells"); } }
}
