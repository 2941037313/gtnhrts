package com.gtnhrts.rts.architect.wire.exec;

/** Internal wiring execution phases; no task state machine is redefined. */
public enum WireExecPhase { PREFLIGHT, SUPPLY, HAND, PLACING, VERIFYING, LOAD_CHECK, DONE, STOPPED }
