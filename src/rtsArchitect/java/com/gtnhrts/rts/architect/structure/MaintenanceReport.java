package com.gtnhrts.rts.architect.structure;

import com.gtnhrts.rts.api.build.FormationIssue;
import java.util.*;

/** Field-only maintenance evidence; DUE/UNKNOWN make the station unavailable for planning. */
public record MaintenanceReport(MaintenanceState state, List<FormationIssue> issues, String evidence) {
    public MaintenanceReport {
        Objects.requireNonNull(state, "state");
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        evidence = evidence == null ? "" : evidence;
    }
    public boolean usable() { return state == MaintenanceState.OK; }
}
