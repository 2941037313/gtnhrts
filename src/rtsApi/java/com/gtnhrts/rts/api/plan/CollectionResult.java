package com.gtnhrts.rts.api.plan;

import java.util.List;
import java.util.Objects;

/** C05 collect result; incomplete collection is explicit via complete/blockerCode/receipts. */
public record CollectionResult(boolean complete, List<Receipt> receipts, String blockerCode) {
    public CollectionResult {
        receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
    }
}
