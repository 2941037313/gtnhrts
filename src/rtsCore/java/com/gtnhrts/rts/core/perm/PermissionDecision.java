package com.gtnhrts.rts.core.perm;

import java.util.Objects;
import java.util.Set;

/** Deterministic authorization result; denied decisions carry only stable codes and a sanitized subject. */
public record PermissionDecision(
        boolean allowed,
        String reasonCode,
        String messageKey,
        String capability,
        String subjectRef,
        long policyRevision) {

    private static final Set<String> DENIAL_CODES = Set.of(
            PermissionCodes.NOT_GRANTED,
            PermissionCodes.UNKNOWN_SUBJECT,
            PermissionCodes.CAPABILITY_NOT_DECLARED,
            PermissionCodes.COMMAND_NOT_ALLOWED,
            PermissionCodes.NAMESPACE_NOT_OWNED,
            PermissionCodes.ORIGIN_NOT_ALLOWED,
            PermissionCodes.PLAYER_SCOPE_MISMATCH,
            PermissionCodes.ADMIN_ONLY);

    public PermissionDecision {
        Objects.requireNonNull(reasonCode, "reasonCode");
        Objects.requireNonNull(messageKey, "messageKey");
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(subjectRef, "subjectRef");
        if (policyRevision < 0) {
            throw new IllegalArgumentException("policyRevision must be >= 0");
        }
        if (!(subjectRef.startsWith("player:") || subjectRef.startsWith("module:")
                || subjectRef.startsWith("origin:"))) {
            throw new IllegalArgumentException("subjectRef must be player/module/origin");
        }
        if (allowed) {
            if (!reasonCode.isEmpty() || !messageKey.isEmpty()) {
                throw new IllegalArgumentException("an allowed decision carries no reason or message key");
            }
        } else {
            if (!DENIAL_CODES.contains(reasonCode)) {
                throw new IllegalArgumentException("denial requires a stable RTS-PERM reason code");
            }
            if (!messageKey.equals(PermissionCodes.messageKey(reasonCode))) {
                throw new IllegalArgumentException("messageKey must match the reason code");
            }
        }
    }

    public static PermissionDecision allow(String capability, String subjectRef, long policyRevision) {
        return new PermissionDecision(true, "", "", capability, subjectRef, policyRevision);
    }

    public static PermissionDecision deny(
            String reasonCode, String capability, String subjectRef, long policyRevision) {
        return new PermissionDecision(false, reasonCode, PermissionCodes.messageKey(reasonCode),
                capability, subjectRef, policyRevision);
    }

    public boolean denied() {
        return !allowed;
    }

    /** The only command-level code for a denied permission decision. */
    public String commandCode() {
        return allowed ? "" : PermissionCodes.COMMAND_DENIED;
    }
}
