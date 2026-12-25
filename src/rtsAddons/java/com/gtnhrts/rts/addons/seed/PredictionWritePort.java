package com.gtnhrts.rts.addons.seed;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.data.ScopeKind;
import com.gtnhrts.rts.api.exploration.SurveyStore;
import java.util.Objects;

/**
 * The only P120 write seam. A production implementation delegates one whole batch to P117's
 * atomic recordPredictedBatch; there is no per-record fallback. A failed call propagates and
 * callers must treat the batch as not written.
 */
@FunctionalInterface
public interface PredictionWritePort {

    /**
     * Atomically persists every PREDICTED deposit in {@code batch}, in one P117 batch commit.
     * Implementations throw on any rejection/failure and never silently drop a record.
     */
    void writeBatch(ScopeId scope, SeedPredictionBatch batch);

    /** P117 survey adapter. Empty batches are trivially successful and do not touch storage. */
    static PredictionWritePort survey(SurveyStore store) {
        Objects.requireNonNull(store, "store");
        return (scope, batch) -> {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(batch, "batch");
            if (scope.kind() != ScopeKind.SOLO && scope.kind() != ScopeKind.MULTIPLAYER) {
                throw new IllegalArgumentException("seed predictions require a SOLO or MULTIPLAYER scope");
            }
            if (batch.isEmpty()) {
                return;
            }
            store.recordPredictedBatch(scope, batch.records());
        };
    }
}
