package com.gtnhrts.rts.core.event;

/** Stable result of publishing one event. */
public record PublishResult(PublishOutcome outcome, long seq, String code) {

    public PublishResult {
        if (outcome == null || code == null) {
            throw new IllegalArgumentException("outcome and code must not be null");
        }
        boolean valid;
        switch (outcome) {
            case ACCEPTED:
                valid = seq >= 1L && code.isEmpty();
                break;
            case DUPLICATE:
                valid = seq == 0L && code.isEmpty();
                break;
            case STALE:
                valid = seq == 0L && EventCodes.STALE.equals(code);
                break;
            case REJECTED:
                valid = seq == 0L && EventCodes.REJECTED.equals(code);
                break;
            default:
                valid = false;
        }
        if (!valid) {
            throw new IllegalArgumentException("Invalid PublishResult for " + outcome);
        }
    }

    public boolean delivered() {
        return outcome == PublishOutcome.ACCEPTED;
    }

    static PublishResult accepted(long seq) {
        return new PublishResult(PublishOutcome.ACCEPTED, seq, "");
    }

    static PublishResult duplicate() {
        return new PublishResult(PublishOutcome.DUPLICATE, 0L, "");
    }

    static PublishResult stale() {
        return new PublishResult(PublishOutcome.STALE, 0L, EventCodes.STALE);
    }

    static PublishResult rejected() {
        return new PublishResult(PublishOutcome.REJECTED, 0L, EventCodes.REJECTED);
    }
}
