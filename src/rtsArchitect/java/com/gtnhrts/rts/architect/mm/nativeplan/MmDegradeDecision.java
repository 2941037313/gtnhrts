package com.gtnhrts.rts.architect.mm.nativeplan;

import java.util.List;
import java.util.Objects;

/** Advisory fallback only: P102 never starts an RTS task, manual operation or rollback itself. */
public record MmDegradeDecision(MmFallback fallback, MmDegradeReason reason, String code, String messageKey,
        List<MmDegradeReason> reasons, String detail, MmNativeAdapter.Evidence evidence, boolean requiresNewPlanConfirmation) {
    public MmDegradeDecision {
        Objects.requireNonNull(fallback); Objects.requireNonNull(reason); Objects.requireNonNull(evidence);
        reasons = List.copyOf(Objects.requireNonNull(reasons)); detail = detail == null ? "" : detail;
        code = code == null ? reason.code() : code; messageKey = messageKey == null ? reason.messageKey() : messageKey;
    }
    public boolean blocked() { return fallback == MmFallback.BLOCKED; }
    public boolean automaticStart() { return false; }
}
