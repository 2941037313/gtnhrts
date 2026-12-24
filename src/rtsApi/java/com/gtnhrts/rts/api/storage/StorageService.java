package com.gtnhrts.rts.api.storage;

import java.util.List;
import java.util.Optional;

public interface StorageService {

    /** Re-reads the storage; unknown/no permission yields Confidence.UNKNOWN, never zero. */
    StorageSnapshot snapshot(StorageRef ref);

    /** Cache for UI/preview only; never evidence for execution or receipt confirmation. */
    Optional<StorageSnapshot> cached(StorageId id);

    StorageProvider providerFor(StorageId id);

    List<StorageRef> knownStorages();
}
