package com.gtnhrts.rts.core.store;

public record RecoveryResult(boolean accepted, String code, String messageKey) {}
