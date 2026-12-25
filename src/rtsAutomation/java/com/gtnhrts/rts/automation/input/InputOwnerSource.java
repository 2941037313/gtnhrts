package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.InputOwner;

/**
 * Main/P107 routing snapshot port. Missing/stale/unknown views fail closed in InputGuard; this
 * interface never owns or changes PlayerControl state. currentOwner() is only a display helper.
 */
@FunctionalInterface
public interface InputOwnerSource {
    InputRouteView current();

    default InputOwner currentOwner() {
        InputRouteView view = current();
        return view == null || !view.available() ? null : view.owner();
    }

    static InputOwnerSource world() {
        return () -> InputRouteView.of(InputOwner.WORLD, 0L, 0L);
    }

    static InputOwnerSource unavailable() {
        return InputRouteView::unavailable;
    }
}
