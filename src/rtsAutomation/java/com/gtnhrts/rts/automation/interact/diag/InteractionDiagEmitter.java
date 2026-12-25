package com.gtnhrts.rts.automation.interact.diag;

/** P010 bridge seam: emits only a prepared draft; ordering/atMs/redaction are outside this package. */
@FunctionalInterface
public interface InteractionDiagEmitter { void emit(InteractionDiagEvent event); }
