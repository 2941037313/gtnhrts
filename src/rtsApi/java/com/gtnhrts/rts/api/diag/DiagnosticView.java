package com.gtnhrts.rts.api.diag;

import java.util.List;
import java.util.Objects;

public record DiagnosticView(
        String id,
        String reasonCode,
        String taskId,
        Severity severity,
        String titleKey,
        List<DiagnosticField> fields,
        List<DiagnosticAction> actions,
        boolean sensitiveHidden,
        String exportRef) {

    public DiagnosticView {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(reasonCode, "reasonCode");
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(titleKey, "titleKey");
        fields = List.copyOf(Objects.requireNonNull(fields, "fields"));
        actions = List.copyOf(Objects.requireNonNull(actions, "actions"));
    }
}
