package com.gtnhrts.rts.architect.wire.exec;

import com.gtnhrts.rts.archcore.wire.model.WireRuleIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** P096 readback issues, with cross-not-connected violations preserved separately. */
public record WireReadbackResult(List<WireRuleIssue> mismatches, List<WireRuleIssue> crossViolations,
        String primaryCode, GridPos failureAt, String detail) {
    public WireReadbackResult {
        mismatches = List.copyOf(Objects.requireNonNull(mismatches, "mismatches"));
        crossViolations = List.copyOf(Objects.requireNonNull(crossViolations, "crossViolations"));
        primaryCode = primaryCode == null ? "" : primaryCode;
        detail = detail == null ? "" : detail;
    }
    public boolean ok() { return mismatches.isEmpty() && crossViolations.isEmpty() && primaryCode.isEmpty(); }
    public List<WireRuleIssue> allIssues() {
        List<WireRuleIssue> all = new ArrayList<>(mismatches);
        for (WireRuleIssue issue : crossViolations) if (!all.contains(issue)) all.add(issue);
        return List.copyOf(all);
    }
}
