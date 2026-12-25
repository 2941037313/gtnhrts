package com.gtnhrts.rts.autocore.plan.core;

import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.autocore.recipe.direction.DirectionKind;
import com.gtnhrts.rts.autocore.recipe.direction.RouteRejectionReason;
import java.util.Objects;

/**
 * One real route candidate in cost/tie order (eligible routes first), followed by rejected
 * catalog routes. kind/rejectionReason are null only where P056 did not expose them.
 */
public record CandidateRouteEvidence(
        int order,
        RecipeId recipeId,
        DirectionKind kind,
        boolean pinned,
        boolean probabilistic,
        RouteAttemptOutcome outcome,
        RouteFailureCause cause,
        String code,
        ResourceKey missingResource,
        RouteRejectionReason rejectionReason) {
    public CandidateRouteEvidence {
        if (order < 0) throw new IllegalArgumentException("order");
        Objects.requireNonNull(recipeId, "recipeId");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(cause, "cause");
        code = code == null ? "" : code;
        if (outcome == RouteAttemptOutcome.DISABLED) {
            Objects.requireNonNull(rejectionReason, "disabled route rejection reason");
        }
        if (outcome == RouteAttemptOutcome.OK && cause != RouteFailureCause.NONE) {
            throw new IllegalArgumentException("OK route cannot carry failure cause");
        }
        if (outcome != RouteAttemptOutcome.OK && cause == RouteFailureCause.NONE) {
            throw new IllegalArgumentException("non-OK route needs typed cause");
        }
    }
    public boolean succeeded() { return outcome == RouteAttemptOutcome.OK; }
}
