package com.gtnhrts.rts.core.task.diag;

import com.gtnhrts.rts.api.diag.DiagnosticAction;
import com.gtnhrts.rts.api.diag.DiagnosticField;
import com.gtnhrts.rts.api.diag.Severity;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Immutable primary reason plus stable evidence and suggested existing task actions. */
public record TaskBlockReason(
        TaskBlockKind kind,
        String reasonCode,
        String messageKey,
        Severity severity,
        long sinceTick,
        boolean requiresPlayerAction,
        List<DiagnosticField> evidence,
        List<DiagnosticAction> suggestedActions) {

    public TaskBlockReason {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(reasonCode, "reasonCode");
        Objects.requireNonNull(messageKey, "messageKey");
        Objects.requireNonNull(severity, "severity");
        if (!reasonCode.matches("RTS-TASK-0(?:0[1-9]|1[0-2])")) {
            throw new IllegalArgumentException("reasonCode must be one of RTS-TASK-001..012");
        }
        if (messageKey.trim().isEmpty()) {
            throw new IllegalArgumentException("messageKey must not be blank");
        }
        if (sinceTick < 0L) {
            throw new IllegalArgumentException("sinceTick must be >= 0");
        }
        evidence = copyEvidence(evidence);
        suggestedActions = copyActions(suggestedActions);
    }

    private static List<DiagnosticField> copyEvidence(List<DiagnosticField> source) {
        Objects.requireNonNull(source, "evidence");
        List<DiagnosticField> copy = new ArrayList<>(source.size());
        for (DiagnosticField field : source) {
            if (field == null) {
                throw new IllegalArgumentException("evidence must not contain null");
            }
            requireKey(field.key());
            copy.add(field);
        }
        return List.copyOf(copy);
    }

    private static List<DiagnosticAction> copyActions(List<DiagnosticAction> source) {
        Objects.requireNonNull(source, "suggestedActions");
        List<DiagnosticAction> copy = new ArrayList<>(source.size());
        for (DiagnosticAction action : source) {
            if (action == null) {
                throw new IllegalArgumentException("suggestedActions must not contain null");
            }
            copy.add(action);
        }
        return List.copyOf(copy);
    }

    static void requireKey(String key) {
        if (key == null || key.trim().isEmpty()) {
            throw new IllegalArgumentException("diagnostic evidence key must not be empty");
        }
    }
}
