package com.gtnhrts.rts.automation.storage.registry;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.List;
import java.util.Map;

/** Stable diagnostic emission without raw keys, coordinates or exception text. */
public final class StorageDiscoveryDiagnostics {
    private StorageDiscoveryDiagnostics() { }

    public static void emit(DiagnosticSink sink, String sessionId, String code, String messageKey) {
        if (sink == null || code == null || code.isEmpty()) return;
        try {
            sink.emit(new DiagnosticEvent(0L, 0L, "automation.storage.registry", code,
                    Severity.WARN, "storage-discovery", sessionId == null ? "unknown" : sessionId,
                    Map.of("code", code), null, null));
        } catch (RuntimeException ignored) {
            // Diagnostics never change discovery/registry decisions.
        }
    }

    public static void emitAll(DiagnosticSink sink, String sessionId, List<String> codes) {
        if (codes == null) return;
        for (String code : codes) emit(sink, sessionId, code, "rts.automation.storage.registry.diagnostic");
    }
}
