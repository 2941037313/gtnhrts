package com.gtnhrts.rts.automation.interact.actions;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Immutable short-key evidence; no chat, tokens, exception text or full player coordinates. */
public record ActionEvidence(Map<String, String> entries) {
    public ActionEvidence {
        if (entries == null) throw new IllegalArgumentException("evidence");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : entries.entrySet()) {
            String k = Objects.requireNonNull(e.getKey(), "key");
            String v = Objects.requireNonNull(e.getValue(), "value");
            if (k.isEmpty() || v.length() > 160) throw new IllegalArgumentException("evidence entry");
            copy.put(k, v);
        }
        entries = Collections.unmodifiableMap(copy);
    }
    public static ActionEvidence of(String k, String v) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        m.put(k, v);
        return new ActionEvidence(m);
    }
}
