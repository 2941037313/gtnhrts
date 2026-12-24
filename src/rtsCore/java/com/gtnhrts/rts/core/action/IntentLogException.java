package com.gtnhrts.rts.core.action;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Journal failure carrying only stable codes and sanitized diagnostic fields. */
public final class IntentLogException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private static final String LOG_FAILURE = "RTS-CORE-016";
    private static final String LOG_INCONSISTENT = "RTS-CORE-012";

    private final String code;
    private final String messageKey;
    private final Map<String, String> fields;

    public IntentLogException(String code, String messageKey, Map<String, String> fields) {
        super(Objects.requireNonNull(code, "code") + ":" + Objects.requireNonNull(messageKey, "messageKey"));
        if (!LOG_FAILURE.equals(code) && !LOG_INCONSISTENT.equals(code)) {
            throw new IllegalArgumentException("code must be RTS-CORE-016 or RTS-CORE-012");
        }
        this.code = code;
        this.messageKey = messageKey;
        this.fields = copyFields(fields);
    }

    public IntentLogException(String code, String messageKey) {
        this(code, messageKey, Collections.<String, String>emptyMap());
    }

    private static Map<String, String> copyFields(Map<String, String> source) {
        Objects.requireNonNull(source, "fields");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "field key"),
                    Objects.requireNonNull(entry.getValue(), "field value"));
        }
        return Collections.unmodifiableMap(copy);
    }

    public String code() {
        return code;
    }

    public String messageKey() {
        return messageKey;
    }

    public Map<String, String> fields() {
        return fields;
    }
}
