package com.gtnhrts.rts.automation.world;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Emits only {@code RTS-INT-007} with the four-field whitelist {@code reason/dimension/count/radius}.
 * Coordinates, block identities and player data are never included. Diagnostic sink failures are isolated.
 */
public final class WorldSnapshotDiagnostics {

    public static final String CODE = "RTS-INT-007";
    public static final String MODULE_ID = "automation.world";
    public static final String REASON_NO_WORLD = "no-world";
    public static final String REASON_NO_PLAYER = "no-player";
    public static final String REASON_UNLOADED_CHUNK = "unloaded-chunk";
    public static final String REASON_BLOCK_READ_FAILED = "block-read-failed";
    public static final String REASON_CLASSIFIER_FAILED = "classifier-failed";

    private final DiagnosticSink sink;

    public WorldSnapshotDiagnostics(DiagnosticSink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    public void emit(String reason, int dimension, int count, int radius, Severity severity) {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(severity, "severity");
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("reason", reason);
        fields.put("dimension", Integer.toString(dimension));
        fields.put("count", Integer.toString(count));
        fields.put("radius", Integer.toString(radius));
        DiagnosticEvent event = new DiagnosticEvent(0L, 0L, MODULE_ID, CODE, severity,
                "world.snapshot", "world", fields, null, null);
        try {
            sink.emit(event);
        } catch (Throwable ignored) {
            // Diagnostics must never replace or hide the world observation result.
        }
    }
}
