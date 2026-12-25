package com.gtnhrts.rts.automation.storage.modded;

import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.Optional;

/** P031 supplies this seam; unresolved refs return empty and never throw. */
@FunctionalInterface
public interface ModdedRefResolver { Optional<ModdedRef> resolve(StorageRef ref); }
