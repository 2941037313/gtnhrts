package com.gtnhrts.rts.automation.storage.ae2;

import com.gtnhrts.rts.api.storage.StorageRef;
import java.util.Optional;

/**
 * Read-only AE2 terminal observation port. Implementations only observe; they never open/click/
 * close windows, submit requests, extract items or mutate AE2 state. Main-thread only.
 */
public interface Ae2TerminalGateway {

    /**
     * Observe the current terminal state for the storage id. Empty means no usable observation;
     * it must never be interpreted as a confirmed empty network.
     */
    Optional<Ae2TerminalObservation> observe(StorageRef ref, long tick);

    /** True only when the gateway confirms this identity still matches the bound terminal/ref. */
    boolean matches(StorageRef ref, Ae2TerminalIdentity identity);
}
