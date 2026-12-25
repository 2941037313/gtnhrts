package com.gtnhrts.rts.automation.machine.topology;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.autocore.machine.topology.TopologyIssue;
import com.gtnhrts.rts.autocore.machine.topology.TopologySnapshot;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Emits only stable issue codes/ids/detail tokens; no coordinates, contents or exception text. */
public final class TopologyDiagnostics {
    public static final String MODULE = "automation.machine.topology";
    private final DiagnosticSink sink;

    public TopologyDiagnostics(DiagnosticSink sink) {
        if (sink == null) throw new IllegalArgumentException("sink");
        this.sink = sink;
    }

    public void emit(TopologySnapshot snapshot) {
        if (snapshot == null) return;
        for (TopologyIssue issue : snapshot.issues()) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("detail", issue.detail());
            if (issue.portId() != null) fields.put("port_id", safe(issue.portId(), 80));
            if (issue.groupId() != null) fields.put("group_id", safe(issue.groupId(), 80));
            fields.put("topology_revision", Long.toString(snapshot.revision()));
            fields.put("topology_complete", Boolean.toString(snapshot.complete()));
            try {
                sink.emit(new DiagnosticEvent(0L, 0L, MODULE, issue.code(), Severity.WARN,
                        issue.messageKey(), "machine-topology", fields, null, null));
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static String safe(String value, int limit) {
        String compact = value.replaceAll("[^A-Za-z0-9_.:-]", "_");
        return compact.length() > limit ? compact.substring(0, limit) : compact;
    }
}
