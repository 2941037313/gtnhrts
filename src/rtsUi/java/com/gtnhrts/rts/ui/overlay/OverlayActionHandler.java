package com.gtnhrts.rts.ui.overlay;

/** Local-only UI actions; never a business command, confirmation, cancellation or execution. */
@FunctionalInterface
public interface OverlayActionHandler {
    boolean handle(String action, String overlayId);
    OverlayActionHandler NONE = (action, overlayId) -> false;
}
