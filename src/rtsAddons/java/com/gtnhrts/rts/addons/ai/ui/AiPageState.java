package com.gtnhrts.rts.addons.ai.ui;

import java.util.List;
import java.util.Objects;

/** Read-only page snapshot; disabled/default-off is represented explicitly, never as usable AI. */
public record AiPageState(boolean enabled, boolean configured, List<AiMessageView> conversation, List<AiApprovalView> approvals,
        List<String> activeRequests, String lastError) {
    public AiPageState {
        conversation = List.copyOf(Objects.requireNonNull(conversation)); approvals = List.copyOf(Objects.requireNonNull(approvals));
        activeRequests = List.copyOf(Objects.requireNonNull(activeRequests));
        lastError = lastError != null && lastError.matches("RTS-AI-[0-9]{3}") ? lastError : "";
    }
    public boolean pageAvailable() { return enabled && configured; }
    public String disabledKey() { return !enabled ? "rts.ai.ui.disabledGoSettings" : !configured ? "rts.ai.ui.notConfigured" : ""; }
}
