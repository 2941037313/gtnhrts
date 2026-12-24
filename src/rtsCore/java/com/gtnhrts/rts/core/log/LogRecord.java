package com.gtnhrts.rts.core.log;

import java.util.Map;
import java.util.Objects;

public record LogRecord(long atMs, String moduleId, LogLevel level, String eventKey, Map<String, String> fields,
        String exceptionClass, String stackRef) {
    public LogRecord {
        Objects.requireNonNull(moduleId, "moduleId");
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(eventKey, "eventKey");
        fields = Map.copyOf(Objects.requireNonNull(fields, "fields"));
    }
}
