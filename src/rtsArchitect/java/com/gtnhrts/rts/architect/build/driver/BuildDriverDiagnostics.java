package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** DiagnosticSink adapter with stable codes and bounded fields; never uses text for control flow. */
public final class BuildDriverDiagnostics {
    private final DiagnosticSink sink;
    private final String moduleId;
    private long seq;

    public BuildDriverDiagnostics(DiagnosticSink sink, String moduleId) {
        this.sink = sink;
        this.moduleId = moduleId == null || moduleId.isBlank() ? "architect.build.driver" : moduleId;
    }

    public static BuildDriverDiagnostics noop() { return new BuildDriverDiagnostics(null, "architect.build.driver"); }

    public void emit(String reasonCode, Severity severity, Map<String, String> fields) {
        if (sink == null) return;
        LinkedHashMap<String, String> safe = new LinkedHashMap<>();
        if (fields != null) {
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                if (entry.getKey().length() > 64 || entry.getValue().length() > 256) continue;
                safe.put(entry.getKey(), entry.getValue());
            }
        }
        sink.emit(new DiagnosticEvent(++seq, 0L, moduleId, Objects.requireNonNull(reasonCode, "reasonCode"),
                Objects.requireNonNull(severity, "severity"), "", "", safe, "", ""));
    }
}
