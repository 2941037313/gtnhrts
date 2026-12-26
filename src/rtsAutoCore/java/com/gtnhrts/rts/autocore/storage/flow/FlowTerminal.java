package com.gtnhrts.rts.autocore.storage.flow;

/** Storage-flow terminal outcomes; UNCERTAIN is never a success. */
public enum FlowTerminal { COMPLETED, PARTIAL, FAILED, CANCELLED, UNCERTAIN }
