package com.gtnhrts.rts.api.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record TaskFailure(String code, String messageKey, Map<String, String> args, boolean retryable) {

    public TaskFailure {
        Objects.requireNonNull(code, "code");
        if (!code.matches("RTS-[A-Z][A-Z0-9]*-[0-9]{3}")) {
            throw new IllegalArgumentException("code must match RTS-<AREA>-<NNN>");
        }
        Objects.requireNonNull(messageKey, "messageKey");
        if (messageKey.isEmpty()) {
            throw new IllegalArgumentException("messageKey must not be empty");
        }
        args = copyArgs(args);
    }

    private static Map<String, String> copyArgs(Map<String, String> source) {
        Objects.requireNonNull(source, "args");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "arg key"),
                    Objects.requireNonNull(entry.getValue(), "arg value"));
        }
        return Collections.unmodifiableMap(copy);
    }
}
