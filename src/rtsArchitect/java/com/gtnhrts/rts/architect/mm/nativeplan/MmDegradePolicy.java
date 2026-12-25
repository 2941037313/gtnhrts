package com.gtnhrts.rts.architect.mm.nativeplan;

import java.util.List;
import java.util.Objects;

/** Deterministic fallback mapping. A decision is advice, never an automatic RTS/manual execution. */
public final class MmDegradePolicy {
    private MmDegradePolicy() { }
    public static MmDegradeDecision decide(MmDegradeReason reason, boolean rtsNativeAvailable, MmNativeAdapter.Evidence evidence, String detail) {
        Objects.requireNonNull(reason); Objects.requireNonNull(evidence);
        MmFallback fallback;
        boolean needsNew=false;
        switch (reason) {
            case CONFLICT, CONFIRMATION_REQUIRED, GUIDE_INVALID, PLAN_STALE -> fallback=MmFallback.BLOCKED;
            case DIMENSION_MISMATCH, CHUNK_UNLOADED, PROTECTION_DENIED, PROTECTION_UNKNOWN -> fallback=MmFallback.BLOCKED;
            case INTERRUPTED -> { fallback=rtsNativeAvailable?MmFallback.RTS_NATIVE:MmFallback.MANUAL_GUIDE; needsNew=true; }
            case MM_UNAVAILABLE, VERSION_UNSUPPORTED, CAPABILITY_UNSUPPORTED, ALIGNMENT_UNSUPPORTED, SCOPE_OR_RANGE,
                    FEATURE_NOT_OBSERVED, DATA_FORBIDDEN, UNKNOWN_MACHINE_TYPE, SOURCE_IDENTITY_MISMATCH,
                    SMART_COPY_UNVERIFIED, CONFIG_OR_ORIENTATION_UNVERIFIED, READBACK_UNVERIFIED ->
                    fallback=rtsNativeAvailable?MmFallback.RTS_NATIVE:MmFallback.MANUAL_GUIDE;
            default -> fallback=MmFallback.BLOCKED;
        }
        return new MmDegradeDecision(fallback,reason,reason.code(),reason.messageKey(),List.of(reason),detail,evidence,needsNew);
    }
    public static MmDegradeDecision decide(List<MmDegradeReason> reasons, boolean rtsNativeAvailable, MmNativeAdapter.Evidence evidence, String detail) {
        Objects.requireNonNull(reasons); if (reasons.isEmpty()) throw new IllegalArgumentException("at least one degrade reason required");
        MmDegradeDecision first=decide(Objects.requireNonNull(reasons.get(0)),rtsNativeAvailable,evidence,detail);
        return new MmDegradeDecision(first.fallback(),first.reason(),first.code(),first.messageKey(),reasons.stream().distinct().toList(),first.detail(),first.evidence(),first.requiresNewPlanConfirmation());
    }
    public static MmDegradeReason reasonForIssueCode(String code) {
        if (code == null) return MmDegradeReason.GUIDE_INVALID;
        return switch (code) {
            case "RTS-BLD-015" -> MmDegradeReason.DIMENSION_MISMATCH;
            case "RTS-BLD-016" -> MmDegradeReason.CHUNK_UNLOADED;
            case "RTS-BLD-017" -> MmDegradeReason.PROTECTION_DENIED;
            case "RTS-BLD-018" -> MmDegradeReason.PROTECTION_UNKNOWN;
            case "RTS-BLD-027" -> MmDegradeReason.MM_UNAVAILABLE;
            case "RTS-BLD-028" -> MmDegradeReason.ALIGNMENT_UNSUPPORTED;
            case "RTS-BLD-029" -> MmDegradeReason.SCOPE_OR_RANGE;
            case "RTS-BLD-030" -> MmDegradeReason.INTERRUPTED;
            case "RTS-BLD-031" -> MmDegradeReason.READBACK_UNVERIFIED;
            case "RTS-BLD-032" -> MmDegradeReason.CONFLICT;
            case "RTS-BLD-035" -> MmDegradeReason.PLAN_STALE;
            default -> MmDegradeReason.GUIDE_INVALID;
        };
    }
}
