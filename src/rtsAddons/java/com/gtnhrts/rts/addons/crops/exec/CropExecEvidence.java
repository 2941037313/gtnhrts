package com.gtnhrts.rts.addons.crops.exec;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Immutable ordered evidence with only the declared P123 evidence keys. */
public final class CropExecEvidence {
    public static final String FIELD_ID = "fieldId";
    public static final String CHECKED = "checked";
    public static final String PLACED = "placed";
    public static final String PLANTED = "planted";
    public static final String HARVESTED = "harvested";
    public static final String SEED_KEY = "seedKey";
    public static final String SPECIES = "species";
    public static final String DROPS_SEEN = "dropsSeen";
    public static final String STORED = "stored";
    public static final String CLEARED = "cleared";
    public static final String TOOL_REMAINING = "toolRemaining";
    public static final String CONFIRMED_AMOUNT = "confirmedAmount";
    public static final String LOST_AMOUNT = "lostAmount";
    public static final String RECEIPT_IDS = "receiptIds";
    private final LinkedHashMap<String, String> values = new LinkedHashMap<>();
    public CropExecEvidence set(String key, Object value) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(value, "value");
        String text = String.valueOf(value);
        if (text.length() > 160) text = text.substring(0, 160);
        values.put(key, text);
        return this;
    }
    public CropExecEvidence addAll(CropExecEvidence other) {
        if (other != null) values.putAll(other.values);
        return this;
    }
    public Map<String, String> values() { return Collections.unmodifiableMap(new LinkedHashMap<>(values)); }
    public String get(String key) { return values.get(key); }
    public String encode() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (out.length() > 0) out.append(';');
            out.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return out.toString();
    }
}
