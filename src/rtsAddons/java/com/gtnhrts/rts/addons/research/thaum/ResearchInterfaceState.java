package com.gtnhrts.rts.addons.research.thaum;

/** Observed research-table interface condition; only READY can be planned against. */
public enum ResearchInterfaceState {
    READY,
    NO_WINDOW,
    WRONG_SCREEN,
    UI_BUSY,
    UNKNOWN_SCREEN
}
