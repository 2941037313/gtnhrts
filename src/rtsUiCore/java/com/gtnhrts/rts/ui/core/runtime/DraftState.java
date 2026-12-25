package com.gtnhrts.rts.ui.core.runtime;
/** Lifecycle of a persisted form draft; failure never triggers an automatic retry. */
public enum DraftState { CLEAN, DIRTY, SUBMITTING, SAVED, FAILED }
