package com.gtnhrts.rts.autocore.recipe.favorite;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Unchecked P077 failure with stable code, message key and sanitized fields. */
public final class FavoriteException extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private final String code;
    private final String messageKey;
    private final Map<String, String> fields;

    public FavoriteException(String code, String messageKey) {
        this(code, messageKey, Map.of());
    }

    public FavoriteException(String code, String messageKey, Map<String, String> fields) {
        super(Objects.requireNonNull(code, "code"));
        this.code = code;
        this.messageKey = Objects.requireNonNull(messageKey, "messageKey");
        this.fields = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(fields, "fields")));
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
