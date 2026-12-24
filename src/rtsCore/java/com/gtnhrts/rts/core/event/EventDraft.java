package com.gtnhrts.rts.core.event;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Immutable caller-supplied event envelope with field privacy and size guards. */
public record EventDraft(
        long tick,
        String topic,
        String aggregateId,
        long revision,
        Map<String, String> fields) {

    public static final int MAX_FIELDS = 32;
    public static final int MAX_VALUE_LENGTH = 256;
    // Lower-case first character; later segments may use camelCase (P027 frozen fields such as operationKey).
    private static final String KEY_PATTERN = "[a-z][A-Za-z0-9._-]{0,47}";
    private static final String AGGREGATE_PATTERN = "[A-Za-z0-9][A-Za-z0-9._:-]{0,127}";
    private static final String[] SENSITIVE_FRAGMENTS = {
        "token", "secret", "password", "apikey", "authorization", "cookie",
        "chat", "seed", "serveraddress", "playername"
    };

    public EventDraft {
        if (tick < 0L) {
            throw invalid("tick must be >= 0");
        }
        if (!EventTopics.isValid(topic)) {
            throw invalid("invalid topic");
        }
        if (aggregateId == null || !aggregateId.matches(AGGREGATE_PATTERN)) {
            throw invalid("invalid aggregateId");
        }
        if (revision < 1L) {
            throw invalid("revision must be >= 1");
        }
        fields = copyFields(fields);
    }

    static Map<String, String> copyFields(Map<String, String> source) {
        if (source == null) {
            throw invalid("fields must not be null");
        }
        if (source.size() > MAX_FIELDS) {
            throw invalid("too many fields");
        }
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) source).entrySet()) {
            Object rawKey = entry.getKey();
            Object rawValue = entry.getValue();
            if (!(rawKey instanceof String) || !(rawValue instanceof String)) {
                throw invalid("field key/value must be non-null strings");
            }
            String key = (String) rawKey;
            String value = (String) rawValue;
            if (!key.matches(KEY_PATTERN)) {
                throw invalid("invalid field key");
            }
            if (value.length() > MAX_VALUE_LENGTH) {
                throw invalid("field value too long");
            }
            if (isSensitiveKey(key)) {
                throw invalid("sensitive field key");
            }
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }

    static boolean isSensitiveKey(String key) {
        String normalized = key.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "").replace(".", "");
        for (String fragment : SENSITIVE_FRAGMENTS) {
            if (normalized.contains(fragment)) {
                return true;
            }
        }
        return false;
    }

    static IllegalArgumentException invalid(String detail) {
        return new IllegalArgumentException(EventCodes.INVALID_EVENT + " " + detail);
    }
}
