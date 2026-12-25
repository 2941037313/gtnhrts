package com.gtnhrts.rts.automation.interact.actions;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Strictly parsed/canonical action args; values are stable literals, never serialized objects. */
public record ActionRequest(ActionKind kind, Map<String, String> args) {
    public ActionRequest {
        if (kind == null || args == null) throw new IllegalArgumentException("request");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : args.entrySet()) {
            if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null || e.getValue().isEmpty()) {
                throw new IllegalArgumentException("arg");
            }
            copy.put(e.getKey(), e.getValue());
        }
        args = Collections.unmodifiableMap(copy);
    }
    public String get(String key) { return args.get(key); }
    public String required(String key) {
        String value = args.get(key);
        if (value == null) throw new IllegalArgumentException("missing:" + key);
        return value;
    }
}
