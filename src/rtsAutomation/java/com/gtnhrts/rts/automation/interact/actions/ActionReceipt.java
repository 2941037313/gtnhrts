package com.gtnhrts.rts.automation.interact.actions;

/** Package-neutral action receipt; not an API reservation/receipt or success token. */
public record ActionReceipt(String actionId, ActionKind kind, ActionStatus status,
        ActionEvidence evidence, long observedAtTick, String code) {
    public ActionReceipt {
        if (actionId == null || actionId.isEmpty() || kind == null || status == null || code == null
                || evidence == null || observedAtTick < 0L) throw new IllegalArgumentException("action receipt");
        if ((status == ActionStatus.ACCEPTED || status == ActionStatus.PARTIAL) && evidence.entries().isEmpty()) {
            throw new IllegalArgumentException("accepted/partial needs evidence");
        }
    }
    public boolean confirmedSuccess() {
        return status == ActionStatus.ACCEPTED && code.isEmpty() && !evidence.entries().isEmpty();
    }
}
