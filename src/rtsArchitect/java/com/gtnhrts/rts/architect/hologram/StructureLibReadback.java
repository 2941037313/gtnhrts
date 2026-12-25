package com.gtnhrts.rts.architect.hologram;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import java.util.*;

/** Read-only evidence from StructureLib or an injected formation verifier; UNKNOWN is never promoted to FORMED. */
public record StructureLibReadback(boolean available, String modVersion, boolean verified,
        FormationState formationState, GridPos controllerWorld, List<FormationIssue> issues,
        String evidence, long observedAtTick) {
    public StructureLibReadback {
        modVersion = modVersion == null ? "" : modVersion;
        Objects.requireNonNull(formationState, "formationState");
        Objects.requireNonNull(controllerWorld, "controllerWorld");
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        evidence = evidence == null ? "" : evidence;
        if (observedAtTick < 0) throw new IllegalArgumentException("observedAtTick must be >= 0");
    }
    public static StructureLibReadback unavailable(String evidence, long observedAtTick) {
        return new StructureLibReadback(false, "", false, FormationState.UNKNOWN,
                new GridPos(0, 0, 0), List.of(), evidence, Math.max(0, observedAtTick));
    }
}
