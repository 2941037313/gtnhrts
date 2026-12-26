package com.gtnhrts.rts.automation.storage.recovery;

import com.gtnhrts.rts.api.storage.StorageRef;

/**
 * Read-only recovery reopen port. Implementations may use new P041/P033/P034-P037 sessions with a
 * fresh openSeq and must never issue ClickOp, close a player's window or inherit old opIds.
 */
public interface TransferRecoveryAccess {
    TransferRecoveryReadOutcome read(StorageRef ref, long nowTick);
    /** Release only a session opened by this read operation; safe when nothing is open. */
    void abort(StorageRef ref);
}
