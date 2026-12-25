package com.gtnhrts.rts.addons.ai.ui;

import com.gtnhrts.rts.api.ext.ai.ToolRequestState;
import java.util.Objects;

/** True cancel presentation: never claim a sent operation did not happen or auto-retry. */
public record AiCancelView(String requestId, boolean cancelled, boolean executing, boolean reconciled) {
    public AiCancelView { Objects.requireNonNull(requestId); if (requestId.isEmpty()) throw new IllegalArgumentException("requestId"); }
    public static AiCancelView from(String requestId, ToolRequestState state, boolean confirmedReconciled) {
        Objects.requireNonNull(state);
        boolean executing = state == ToolRequestState.EXECUTING || state == ToolRequestState.UNCERTAIN;
        return new AiCancelView(requestId, state == ToolRequestState.CANCELLED, executing, confirmedReconciled);
    }
    public String statusKey() { if (reconciled && cancelled) return "rts.ai.ui.cancel.stoppedUnsent"; if (executing) return "rts.ai.ui.cancel.sentReconcile"; if (cancelled) return "rts.ai.ui.cancel.stopped"; return "rts.ai.ui.cancel.notCancelled"; }
}
