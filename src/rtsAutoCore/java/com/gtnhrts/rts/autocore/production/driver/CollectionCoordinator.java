package com.gtnhrts.rts.autocore.production.driver;

import com.gtnhrts.rts.api.plan.*;
import java.util.*;

/** Collection is complete only with complete=true, explicit empty blocker and no unconfirmed/stale receipt. */
public final class CollectionCoordinator {
    public record Decision(boolean complete, boolean needsAttention, boolean releaseAllowed, long confirmedDelta, String code) { }
    public Decision evaluate(CollectionResult result, int targetRequired) {
        Objects.requireNonNull(result, "result");
        if (targetRequired < 0) throw new IllegalArgumentException("targetRequired");
        if (result.complete() && (result.blockerCode() == null || result.blockerCode().isEmpty()) && result.receipts().isEmpty())
            return new Decision(false, true, false, 0L, "RTS-RES-011");
        long confirmed = 0L; boolean blocked = false; String code = "";
        for (Receipt r : result.receipts()) {
            if (r == null) return new Decision(false, true, false, 0L, "RTS-RES-015");
            if (r.status() == ReceiptStatus.CONFIRMED || r.status() == ReceiptStatus.PARTIAL) confirmed += r.observed();
            if (r.status() == ReceiptStatus.UNCONFIRMED || r.status() == ReceiptStatus.STALE) { blocked = true; code = "RTS-RES-012"; }
            if (r.status() == ReceiptStatus.FAILED && code.isEmpty()) { blocked = true; code = "RTS-EXEC-011"; }
        }
        if (result.blockerCode() != null && !result.blockerCode().isEmpty()) { blocked = true; if (code.isEmpty()) code = result.blockerCode().matches("RTS-[A-Z]+-[0-9]{3}") ? result.blockerCode() : "RTS-RES-015"; }
        if (!result.complete()) { blocked = true; if (code.isEmpty()) code = "RTS-RES-015"; }
        if (blocked) return new Decision(false, true, false, confirmed, code);
        if (targetRequired > 0 && confirmed < targetRequired) return new Decision(false, true, false, confirmed, "RTS-EXEC-011");
        return new Decision(true, false, true, confirmed, "");
    }
}
