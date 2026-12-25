package com.gtnhrts.rts.automation.input;

import com.gtnhrts.rts.api.nav.InputOwner;

/** Any non-WORLD owner yields; IME/text is the highest layer and never receives synthetic input. */
public final class ImeYieldPolicy {
    public boolean blocksSynthetic(InputRouteView view) {
        return view == null || !view.available() || view.owner() == null || view.owner() != InputOwner.WORLD;
    }

    public boolean isImeOrText(InputOwner owner) {
        return owner == InputOwner.IME_COMPOSING || owner == InputOwner.TEXT_FIELD;
    }

    public boolean mustReleaseOnOwnerChange(InputOwner previous, InputOwner current) {
        return current == null || current != InputOwner.WORLD
                || (previous != null && previous != InputOwner.WORLD);
    }

    /** Enter belongs exclusively to IME/text/page routing; this package never synthesizes it. */
    public boolean isImeEnter(int keyCode, InputOwner owner, boolean enterKeyCode) {
        return isImeOrText(owner) && enterKeyCode;
    }
}
