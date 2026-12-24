package com.gtnhrts.rts.api.config;

public record ConfigUpdate(
        boolean accepted,
        String code,
        String messageKey,
        boolean restartRequired,
        long revision) {

    public ConfigUpdate {
        if (revision < 0L) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
    }
}
