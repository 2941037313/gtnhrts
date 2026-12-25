package com.gtnhrts.rts.autocore.window;

import com.gtnhrts.rts.api.interact.ClickStatus;
import java.util.Objects;

/** One immutable opId ledger row; the first result is retained forever within the session. */
public record ClickLedgerEntry(String opId, boolean sent, ClickStatus status, int acceptedCount, long atTick) {
    public ClickLedgerEntry {
        Objects.requireNonNull(opId, "opId");
        Objects.requireNonNull(status, "status");
        if (opId.isEmpty() || acceptedCount < 0 || atTick < 0L) throw new IllegalArgumentException("ledger entry");
        if (!sent && status != ClickStatus.NOT_SENT) throw new IllegalArgumentException("unsent entry must be NOT_SENT");
        if (sent && status == ClickStatus.NOT_SENT) throw new IllegalArgumentException("sent entry cannot be NOT_SENT");
    }
}
