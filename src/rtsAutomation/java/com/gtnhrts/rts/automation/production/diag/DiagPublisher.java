package com.gtnhrts.rts.automation.production.diag;

import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.autocore.production.diag.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One-way bounded publisher to P010; deterministic, no wall clock/threads/files. */
public final class DiagPublisher {
    private final DiagnosticSink sink;
    private final String moduleId;
    private long sequence;
    private final java.util.Set<String> emittedKeys = new java.util.HashSet<>();
    public DiagPublisher(DiagnosticSink sink) { this(sink, "production.diag"); }
    public DiagPublisher(DiagnosticSink sink, String moduleId) {
        this.sink = java.util.Objects.requireNonNull(sink, "sink");
        this.moduleId = moduleId == null || moduleId.isBlank() ? "production.diag" : moduleId;
    }
    public int publish(ProductionDiagnosticCollector.Report report) {
        if (report == null) return 0;
        List<FailureEvidence> ordered = EvidenceOrder.normalize(report.evidence());
        int count = 0;
        for (FailureEvidence e : ordered) {
            String key = e.orderId() + "|" + e.stageIndex() + "|" + e.receiptId() + "|" + e.code() + "|"
                    + e.evidenceRef() + "|" + e.tick() + "|" + e.state();
            if (!emittedKeys.add(key)) continue;
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("stageIndex", Integer.toString(e.stageIndex()));
            fields.put("category", e.category().name());
            fields.put("code", e.code());
            fields.put("tick", Long.toString(e.tick()));
            fields.put("state", bound(e.state()));
            fields.put("messageKey", FailureClassifier.messageKey(e.category()));
            DiagnosticEvent event = new DiagnosticEvent(++sequence, 0L, moduleId, e.code(),
                    e.category() == FailureClassifier.Category.EVIDENCE_INCOMPLETE ? Severity.WARN : Severity.INFO,
                    e.orderId(), "production.diag", Map.copyOf(fields), null, null);
            sink.emit(event); count++;
        }
        return count;
    }
    private static String bound(String value) {
        if (value == null) return "";
        String cleaned = value.replaceAll("[^A-Za-z0-9_.:-]", "_");
        return cleaned.length() > 48 ? cleaned.substring(0, 48) : cleaned;
    }
}
