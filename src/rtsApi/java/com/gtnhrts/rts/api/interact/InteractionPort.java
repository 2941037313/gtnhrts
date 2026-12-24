package com.gtnhrts.rts.api.interact;

/**
 * The only world-window interaction path. open is non-blocking and allocates a new openSeq;
 * read/click/close operate on confirmed server windows and never replay an unconfirmed opId.
 */
public interface InteractionPort {

    InteractionSession open(InteractionTarget target, OpenPolicy policy);

    WindowSnapshot read(InteractionSession session);

    ClickReceipt click(InteractionSession session, ClickOp op);

    CloseReceipt close(InteractionSession session, CloseReason reason);

    void abortPending(InteractionSession session, String reason);
}
