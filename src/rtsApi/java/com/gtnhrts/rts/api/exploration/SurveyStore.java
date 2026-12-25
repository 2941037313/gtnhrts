package com.gtnhrts.rts.api.exploration;

import com.gtnhrts.rts.api.data.ScopeId;
import java.util.List;

/**
 * Read/write survey facts for SOLO and MULTIPLAYER world scopes. Implementations persist each
 * mutation through P009 DataStore and never hold global state.
 */
public interface SurveyStore {

    /** Snapshot for one dimension, filtered to intersecting records; null box means everything. */
    SurveySnapshot snapshot(ScopeId scope, int dimension, ScanScope box);

    /** Whole snapshot for one dimension. */
    default SurveySnapshot snapshot(ScopeId scope, int dimension) {
        return snapshot(scope, dimension, null);
    }

    /**
     * Records directly measured evidence. {@code deposit} and every evidence entry must carry
     * {@link EvidenceGrade#MEASURED}; the returned snapshot has a new revision.
     */
    SurveySnapshot recordMeasured(ScopeId scope, Deposit deposit, List<OreEvidence> evidence);

    /** Convenience for a measured deposit without separate evidence records. */
    default SurveySnapshot recordMeasured(ScopeId scope, Deposit deposit) {
        return recordMeasured(scope, deposit, List.of());
    }

    /**
     * Records evidence inferred from adjacency or vein rules. It can never be written as
     * measured or overwrite a measured deposit.
     */
    SurveySnapshot recordInferred(ScopeId scope, Deposit deposit, List<OreEvidence> evidence);

    /** Convenience for an inferred deposit without separate evidence records. */
    default SurveySnapshot recordInferred(ScopeId scope, Deposit deposit) {
        return recordInferred(scope, deposit, List.of());
    }

    /**
     * P120's only prediction write path: all entries must be PREDICTED, share one dimension
     * and be committed by one atomic save. Existing measured/inferred/depleted records are
     * never replaced or merged.
     */
    SurveySnapshot recordPredictedBatch(ScopeId scope, List<Deposit> predictions);

    /** Persists one bounded scan result and its measured hits as coverage/evidence. */
    SurveySnapshot recordScan(ScopeId scope, ScanResult result);

    /**
     * Marks a deposit depleted only after a fresh, confirmed depletion recheck. The recheck
     * evidence must be at the same tick and inside the deposit bounds; unloaded or unreachable
     * ground cannot be supplied as such evidence.
     */
    SurveySnapshot markDepleted(ScopeId scope, int dimension, String depositId, String reason, long tick,
            OreEvidence recheck);

    /** Deposit ids whose DEPLETED grade is due for recheck at {@code nowTick}. */
    List<String> needsRecheck(ScopeId scope, int dimension, long nowTick, long intervalTicks);
}
