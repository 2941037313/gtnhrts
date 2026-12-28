package com.gtnhrts.rts.architect.build.diag;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import java.util.Objects;
import java.util.Optional;

/** One immutable, deterministic finding. Unknown positions stay empty rather than guessed. */
public record BuildFinding(String code, BuildFindingKind kind, Severity severity, int stepIndex,
        Optional<GridPos> worldPos, String expected, String actual, String detail, BuildEvidence evidence) {
    public BuildFinding {
        BuildDiagCodeMap.Mapping mapped = BuildDiagCodeMap.mapping(code);
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(worldPos, "worldPos");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(actual, "actual");
        Objects.requireNonNull(detail, "detail");
        Objects.requireNonNull(evidence, "evidence");
        if (mapped.kind() != kind || mapped.severity() != severity) throw new IllegalArgumentException("code map mismatch");
        if (stepIndex < -1 || expected.length() > 192 || actual.length() > 192 || detail.length() > 192
                || !detail.matches("[A-Za-z0-9_.:+-]{1,192}")) {
            throw new IllegalArgumentException("finding bounds");
        }
    }
    public static BuildFinding of(String code, int stepIndex, Optional<GridPos> pos, String expected,
            String actual, String detail, BuildEvidence evidence) {
        BuildDiagCodeMap.Mapping m = BuildDiagCodeMap.mapping(code);
        return new BuildFinding(code, m.kind(), m.severity(), stepIndex, pos, expected, actual, detail, evidence);
    }
}
