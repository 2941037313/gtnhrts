package com.gtnhrts.rts.automation.storage.ae2;

import com.gtnhrts.rts.api.storage.StorageId;
import java.util.Objects;

/**
 * Read-only preflight probe for P071/P041. It never submits an AE2 request, clicks or withdraws;
 * canWithdrawExisting is a precondition only and false for EMPTY_CONFIRMED/UNKNOWN/stale states.
 */
public final class Ae2TerminalProbe {

    private final Ae2TerminalProvider provider;

    public Ae2TerminalProbe(Ae2TerminalProvider provider) {
        this.provider = Objects.requireNonNull(provider, "provider");
    }

    public Ae2SyncState syncState(StorageId id) {
        return provider.probeState(id);
    }

    public boolean canWithdrawExisting(StorageId id, long tick) {
        return provider.canWithdraw(id, tick);
    }

    public boolean emptyConfirmed(StorageId id) {
        return provider.emptyConfirmed(id);
    }
}
