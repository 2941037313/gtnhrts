package com.gtnhrts.rts.api.diag;

import java.util.Objects;

public record DiagnosticAction(
        String id,
        String labelKey,
        String commandType,
        String target,
        boolean requiresConfirm) {

    public DiagnosticAction {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(labelKey, "labelKey");
        Objects.requireNonNull(commandType, "commandType");
    }
}
