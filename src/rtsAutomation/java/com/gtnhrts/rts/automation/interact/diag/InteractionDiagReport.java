package com.gtnhrts.rts.automation.interact.diag;

import com.gtnhrts.rts.api.diag.DiagnosticView;
import java.util.Objects;

/** Immutable report shared by P041/P042/P043/P046/P049 and read-only diagnostic views. */
public record InteractionDiagReport(String reportId, String sessionId, String operationId, InteractionDiagEntry entry,
        WindowEvidence window, DiagnosticView view, InteractionDiagEvent event) {
    public InteractionDiagReport {
        Objects.requireNonNull(reportId, "reportId"); Objects.requireNonNull(sessionId, "sessionId");
        operationId = operationId == null ? "" : operationId;
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(view, "view"); Objects.requireNonNull(event, "event");
        if (view.taskId() != null || view.exportRef() != null || !view.actions().isEmpty())
            throw new IllegalArgumentException("interaction diagnostic view must be read-only without actions/export/task");
    }
}
