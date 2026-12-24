package com.gtnhrts.rts.core.log;

import java.util.Locale;

public enum LogLevel {
    TRACE, DEBUG, INFO, WARN, ERROR;

    /** Case-insensitive parse; blank or unknown returns null (caller falls back to INFO). */
    public static LogLevel parse(String value) {
        if (value == null || value.trim().isEmpty()) {
            return null;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    public boolean permits(LogLevel configured) {
        return ordinal() >= configured.ordinal();
    }
}
