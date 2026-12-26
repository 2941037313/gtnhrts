package com.gtnhrts.rts.autocore.transfer.recovery;

import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.Objects;

/** Fresh read-only observation applied to an immutable recovery record. */
public record TransferRecoveryRequest(TransferRecoveryRecord record, StorageSnapshot sourceNow, StorageSnapshot destNow, long nowTick) {
    public TransferRecoveryRequest {
        Objects.requireNonNull(record, "record");
        if (nowTick < record.lastProgressTick()) throw new IllegalArgumentException("clock must not rewind");
    }
}
