package com.gtnhrts.rts.automation.interact.window;

import com.gtnhrts.rts.api.interact.InteractionTarget;
import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.Optional;

/** P034-P037 supply target/layout adaptation; P041 never invents coordinates. Missing mapping fails closed. */
@FunctionalInterface
public interface StorageWindowDirectory {
    Optional<InteractionTarget> targetFor(StorageRef ref);
}
