package com.gtnhrts.rts.autocore.plan.budget;

import java.util.Objects;

/** Result of a live generation/worldRevision/policy check. */
public record GenerationVerdict(boolean current, String code, String reason) {

    public GenerationVerdict {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(reason, "reason");
        if (current && !code.isEmpty()) {
            throw new IllegalArgumentException("a current verdict has no error code");
        }
        if (!current && code.isEmpty()) {
            throw new IllegalArgumentException("a stale verdict requires a code");
        }
    }

    public static GenerationVerdict live() {
        return new GenerationVerdict(true, "", "");
    }

    public static GenerationVerdict stale(String code, String reason) {
        return new GenerationVerdict(false, Objects.requireNonNull(code, "code"),
                Objects.requireNonNull(reason, "reason"));
    }
}
