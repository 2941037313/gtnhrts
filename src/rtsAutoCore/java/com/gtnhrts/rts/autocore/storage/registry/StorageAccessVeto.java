package com.gtnhrts.rts.autocore.storage.registry;

import java.util.Optional;

/** External protection/permission hook; it may only keep or lower the policy decision. */
@FunctionalInterface
public interface StorageAccessVeto {

    Optional<StorageAccessDecision> veto(StorageCatalogEntry entry, StorageIntent intent, long tick);
}
