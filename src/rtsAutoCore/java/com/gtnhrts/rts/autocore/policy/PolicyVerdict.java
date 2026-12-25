package com.gtnhrts.rts.autocore.policy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Deterministic evaluation output; revision mismatch requires re-evaluation, never reuse. */
public record PolicyVerdict(
        Decision decision,
        String reason,
        String code,
        long policyRevision,
        Set<String> conflictIds) {
    public enum Decision {
        ALLOW,
        DENY,
        UNKNOWN
    }

    public PolicyVerdict {
        Objects.requireNonNull(decision, "decision");
        if (reason == null) throw new IllegalArgumentException("reason");
        if (code == null) throw new IllegalArgumentException("code");
        if (policyRevision < 0L) throw new IllegalArgumentException("policyRevision");
        if (conflictIds == null) throw new IllegalArgumentException("conflictIds");
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String id : conflictIds) {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("conflictId");
            ids.add(id);
        }
        conflictIds = Collections.unmodifiableSet(ids);
    }

    public boolean allowed() {
        return decision == Decision.ALLOW;
    }

    public static PolicyVerdict allow(long revision, String reason) {
        return new PolicyVerdict(Decision.ALLOW, reason, "", revision, Set.of());
    }

    public static PolicyVerdict deny(long revision, String code, String reason, Set<String> ids) {
        return new PolicyVerdict(Decision.DENY, reason, code, revision, ids);
    }

    public static PolicyVerdict unknown(long revision, String reason) {
        return new PolicyVerdict(Decision.UNKNOWN, reason, PolicyCodes.UNKNOWN, revision, Set.of());
    }
}
