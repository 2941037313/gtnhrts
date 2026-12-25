package com.gtnhrts.rts.architect.mm.guided;

import java.util.Objects;

/** Read-only evidence for P103; no NBT or inventory contents. */
public record MmGuidedEvidence(String planId, String planHash, String modVersion, String source,
        long worldRevision, long observedAtTick, String detail) {
    public MmGuidedEvidence {
        Objects.requireNonNull(planId); Objects.requireNonNull(planHash); Objects.requireNonNull(modVersion);
        Objects.requireNonNull(source); Objects.requireNonNull(detail);
        if (worldRevision < 0 || observedAtTick < 0) throw new IllegalArgumentException("negative evidence revision/tick");
    }
    public static MmGuidedEvidence from(MmReadback rb, String detail) {
        return new MmGuidedEvidence(rb.planId(), rb.planHash(), rb.mmState().modVersion(), rb.mmState().source(),
                rb.worldRevision(), rb.observedAtTick(), detail == null ? "" : detail);
    }
    @Override public String toString() {
        return "plan=" + planId + ";planHash=" + planHash + ";mod=" + modVersion + ";source=" + source
                + ";revision=" + worldRevision + ";tick=" + observedAtTick + ";detail=" + detail;
    }
}
