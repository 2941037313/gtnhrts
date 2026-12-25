package com.gtnhrts.rts.core.replay;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record ReplayEvent(long seq, long tick, String kind, String source, String target, String payloadDigest,
        Map<String, String> redactedFields) {
    public ReplayEvent {
        Objects.requireNonNull(kind, "kind"); Objects.requireNonNull(source, "source"); Objects.requireNonNull(target, "target");
        Objects.requireNonNull(payloadDigest, "payloadDigest");
        if (seq < 0 || tick < 0 || kind.isBlank() || source.isBlank() || target.isBlank()
                || !payloadDigest.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("invalid replay event");
        redactedFields = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(redactedFields, "redactedFields")));
    }
}
