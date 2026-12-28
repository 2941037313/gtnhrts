package com.gtnhrts.rts.architect.build.diag;

import java.util.List;
import java.util.Objects;

/** Coherent immutable view for P110/P112 export adapters; no UI strings or execution capability. */
public record BuildDiagnosticSnapshot(BuildReportEvidence evidence, BuildProgress progress,
        List<BuildFinding> findings, List<BuildDiagLocation> locations,
        List<BuildRepairSuggestion> repairSuggestions, BuildAcceptanceReport acceptance) {
    public BuildDiagnosticSnapshot {
        Objects.requireNonNull(evidence, "evidence");
        Objects.requireNonNull(progress, "progress");
        Objects.requireNonNull(acceptance, "acceptance");
        findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        locations = List.copyOf(Objects.requireNonNull(locations, "locations"));
        repairSuggestions = List.copyOf(Objects.requireNonNull(repairSuggestions, "repairSuggestions"));
    }
}
