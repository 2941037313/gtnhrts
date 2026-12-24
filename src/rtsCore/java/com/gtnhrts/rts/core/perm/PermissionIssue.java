package com.gtnhrts.rts.core.perm;

import java.util.Objects;

/** Startup assembly issue (code RTS-PERM-008) with a short, stable detail token. */
public record PermissionIssue(
        String code,
        String subjectRef,
        String capability,
        String messageKey,
        String detail) {

    public PermissionIssue {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(subjectRef, "subjectRef");
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(messageKey, "messageKey");
        Objects.requireNonNull(detail, "detail");
        if (!PermissionCodes.INVALID_DECLARATION.equals(code)) {
            throw new IllegalArgumentException("assembly issues use RTS-PERM-008");
        }
        if (messageKey.isEmpty() || detail.isEmpty()) {
            throw new IllegalArgumentException("messageKey and detail must not be empty");
        }
    }
}
