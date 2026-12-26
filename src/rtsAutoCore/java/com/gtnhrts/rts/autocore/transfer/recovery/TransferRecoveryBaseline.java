package com.gtnhrts.rts.autocore.transfer.recovery;

import com.gtnhrts.rts.api.storage.StorageSnapshot;

/** Captured pre-transfer snapshots; null snapshots mean no persisted baseline and are never inferred. */
public record TransferRecoveryBaseline(long capturedAtTick, StorageSnapshot source, StorageSnapshot dest) {
    public TransferRecoveryBaseline {
        if (capturedAtTick < 0L) throw new IllegalArgumentException("capturedAtTick");
    }
}
