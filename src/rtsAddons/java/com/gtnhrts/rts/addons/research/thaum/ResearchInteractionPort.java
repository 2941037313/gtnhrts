package com.gtnhrts.rts.addons.research.thaum;

import java.util.Objects;

/**
 * The only action seam. An implementation must map the neutral move to the already-open
 * research table through the project's unified interaction/window path, and must fail closed
 * when that mapping or window is unavailable. The driver always reads back independently;
 * APPLIED is only an acknowledgement, never proof of completion.
 */
@FunctionalInterface
public interface ResearchInteractionPort {
    enum ActionStatus {
        APPLIED,
        PENDING_ACK,
        REJECTED,
        UNAVAILABLE,
        PLAYER_TOOK_OVER,
        WINDOW_LOST,
        WRONG_SCREEN
    }

    record ActionResult(ActionStatus status, String messageKey) {
        public ActionResult {
            Objects.requireNonNull(status, "status");
            messageKey = messageKey == null ? "" : messageKey;
        }
    }

    ActionResult apply(ResearchMove move, ResearchObservation before);
}
