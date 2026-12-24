package com.gtnhrts.rts.api.build;

import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.List;
import java.util.Objects;

/**
 * Read-back formation evidence. {@code state} is decided only by a {@link FormationVerifier}; the
 * evidence text explains the read-back source/revision and is never used for control flow.
 */
public record FormationResult(
        FormationState state,
        GridPos controllerWorld,
        List<FormationIssue> issues,
        String evidence) {

    public FormationResult {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(controllerWorld, "controllerWorld");
        issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
        Objects.requireNonNull(evidence, "evidence");
    }
}
