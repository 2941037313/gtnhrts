package com.gtnhrts.rts.api.nav;

/** Single input owner; priority decreases from left to right. */
public enum InputOwner {
    IME_COMPOSING,
    TEXT_FIELD,
    MODAL,
    POPUP,
    OVERLAY,
    NEI,
    PAGE,
    WORLD,
    AUTOMATION_GUARD
}
