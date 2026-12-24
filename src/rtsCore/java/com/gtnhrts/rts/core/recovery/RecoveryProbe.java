package com.gtnhrts.rts.core.recovery;

import com.gtnhrts.rts.api.storage.StorageSnapshot;
import java.util.List;

/** Read-only observation port; unknown/unavailable must be explicit, never fabricated as zero. */
public interface RecoveryProbe {
    int dimension();
    long tick();
    long worldRevision();
    List<StorageSnapshot> storageSnapshots();
}
