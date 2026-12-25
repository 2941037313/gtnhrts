package com.gtnhrts.rts.automation.recipe.favorite;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.autocore.recipe.favorite.FavoriteCodes;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Sanitized diagnostics: stable codes and whitelist tokens only, never names, ids or file bytes. */
public final class FavoriteDiagnostics {

    private final DiagnosticSink sink;

    public FavoriteDiagnostics(DiagnosticSink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    public void code(String code, String messageKey, String kind, String detail) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("code", safe(code));
        if (kind != null) {
            fields.put("kind", safe(kind));
        }
        if (detail != null && !detail.isEmpty()) {
            fields.put("detail", safe(detail));
        }
        try {
            sink.emit(new DiagnosticEvent(0L, 0L, FavoriteCodes.MODULE_ID, safe(code), Severity.WARN,
                    messageKey == null ? "" : messageKey, "recipe-favorite", fields, null, null));
        } catch (RuntimeException ignored) {
            // Diagnostics must never break favorite storage/export operations.
        }
    }

    private static String safe(String value) {
        if (value == null) {
            return "";
        }
        String compact = value.replaceAll("[^A-Za-z0-9_.:-]", "_");
        return compact.length() > 64 ? compact.substring(0, 64) : compact;
    }
}
