package com.gtnhrts.rts.api.exploration;

/**
 * How strongly a survey record is supported.
 *
 * <p>The grade is never inferred from a coordinate or from a prediction model. Only
 * {@link #MEASURED} records may be offered to mining actions; {@link #PREDICTED},
 * {@link #INFERRED}, {@link #UNKNOWN} and {@link #DEPLETED} stay visible but are not targets.</p>
 */
public enum EvidenceGrade {
    /** Directly observed block, drop, coordinate and time. */
    MEASURED,
    /** Derived from an adjacent block or a vein rule; not a direct observation. */
    INFERRED,
    /** Produced by a seed/model tool (P120); never created by a scan. */
    PREDICTED,
    /** A recheck observed the deposit gone; needs periodic or on-entry recheck. */
    DEPLETED,
    /** Unknown evidence; never a target. */
    UNKNOWN;

    /** True only for direct measured evidence suitable for P118 target selection. */
    public boolean mayTarget() {
        return this == MEASURED;
    }

    /** True for grades which explicitly require a later re-observation. */
    public boolean requiresRecheck() {
        return this == DEPLETED;
    }

    /** True when this grade is a prediction and must be kept in its own display layer. */
    public boolean isPrediction() {
        return this == PREDICTED;
    }
}
