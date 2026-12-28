package com.gtnhrts.rts.core.update;

import java.util.Objects;

public record UpdateCheckResult(UpdateState state, UpdateManifest manifest, String reasonCode,
        String messageKey, long checkedAt) {
    public UpdateCheckResult {
        Objects.requireNonNull(state, "state");
        reasonCode = reasonCode == null ? "" : reasonCode;
        messageKey = messageKey == null ? "" : messageKey;
        if (checkedAt < 0) throw new IllegalArgumentException("checkedAt");
    }
    public boolean offersUpdate() { return state == UpdateState.AVAILABLE && manifest != null; }
}
