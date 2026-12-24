package com.gtnhrts.rts.api.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record CommandResult(
        CommandId id,
        boolean accepted,
        String code,
        String messageKey,
        Map<String, String> data,
        long revision) {

    public CommandResult {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(messageKey, "messageKey");
        data = copyData(data);
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be >= 0");
        }
        if (!accepted && (code.isEmpty() || messageKey.isEmpty())) {
            throw new IllegalArgumentException("rejected result needs non-empty code and messageKey");
        }
    }

    private static Map<String, String> copyData(Map<String, String> source) {
        Objects.requireNonNull(source, "data");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "data key"),
                    Objects.requireNonNull(entry.getValue(), "data value"));
        }
        return Collections.unmodifiableMap(copy);
    }
}
