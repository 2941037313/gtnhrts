package com.gtnhrts.rts.core.view;

import com.gtnhrts.rts.core.event.EventCodes;

/** Result of publishing a view snapshot; revision is the effective/current revision. */
public record ViewPublishResult(ViewPublishOutcome outcome, long revision, String code) {

    public ViewPublishResult {
        if (outcome == null || code == null || revision < 0L) {
            throw new IllegalArgumentException("Invalid ViewPublishResult");
        }
        boolean valid;
        switch (outcome) {
            case APPLIED:
            case DUPLICATE:
                valid = revision >= 1L && code.isEmpty();
                break;
            case STALE:
                valid = revision >= 1L && EventCodes.STALE.equals(code);
                break;
            case CONFLICT:
                valid = revision >= 1L && EventCodes.CONFLICT.equals(code);
                break;
            case TYPE_MISMATCH:
                valid = revision >= 1L && EventCodes.TYPE_MISMATCH.equals(code);
                break;
            case REJECTED:
                valid = EventCodes.REJECTED.equals(code)
                        || (EventCodes.VIEW_CAPACITY.equals(code) && revision == 0L);
                break;
            default:
                valid = false;
        }
        if (!valid) {
            throw new IllegalArgumentException("Invalid ViewPublishResult for " + outcome);
        }
    }
}
