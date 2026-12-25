package com.gtnhrts.rts.automation.interact.diag;

/** Bounded evidence/presentation limits; deterministic constants only, never wall-clock driven. */
public record InteractionDiagPolicy(int maxRememberedEntries, int maxFields, int maxValueChars,
        boolean includeTargetPosition) {
    public InteractionDiagPolicy {
        if (maxRememberedEntries <= 0 || maxFields <= 0 || maxValueChars <= 0)
            throw new IllegalArgumentException("diagnostic policy limits must be positive");
    }
    public static InteractionDiagPolicy standard() { return new InteractionDiagPolicy(64, 20, 64, true); }
}
