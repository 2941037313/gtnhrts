package com.gtnhrts.rts.automation.storage.policy;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Sanitized diagnostics: stable codes and rule ids/dimensions only; never coordinates or raw data. */
public final class PolicyDiagnostics {
    public static final String MODULE_ID = "automation.storage.policy";
    private final DiagnosticSink sink;

    public PolicyDiagnostics(DiagnosticSink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    public void code(String code, String messageKey, String kind, String ruleId, Integer dimension) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("code", safe(code));
        if (kind != null) fields.put("kind", safe(kind));
        if (ruleId != null) fields.put("rule_id", safe(ruleId));
        if (dimension != null) fields.put("dimension", Integer.toString(dimension));
        try {
            sink.emit(new DiagnosticEvent(0L, 0L, MODULE_ID, safe(code), Severity.WARN,
                    messageKey == null ? "" : messageKey, "storage-policy", fields, null, null));
        } catch (RuntimeException ignored) {
        }
    }

    private static String safe(String value) {
        if (value == null) return "";
        String compact = value.replaceAll("[^A-Za-z0-9_.:-]", "_");
        return compact.length() > 64 ? compact.substring(0, 64) : compact;
    }
}
