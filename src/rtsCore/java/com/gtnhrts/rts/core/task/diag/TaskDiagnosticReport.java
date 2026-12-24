package com.gtnhrts.rts.core.task.diag;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskState;
import com.gtnhrts.rts.api.diag.DiagnosticView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Immutable single-task diagnostic result; views are either empty (healthy/running) or one. */
public record TaskDiagnosticReport(
        TaskId taskId,
        long revision,
        TaskState state,
        TaskProgressSnapshot progress,
        TaskBlockReason blockingReason,
        List<DiagnosticView> diagnosticViews,
        long observedAtTick) {

    public TaskDiagnosticReport {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(progress, "progress");
        if (revision < 0L || observedAtTick < 0L) {
            throw new IllegalArgumentException("revision and observedAtTick must be >= 0");
        }
        if (!progress.taskId().equals(taskId) || progress.revision() != revision
                || progress.state() != state || progress.observedAtTick() != observedAtTick) {
            throw new IllegalArgumentException("progress snapshot does not belong to this task/revision/state/tick");
        }
        Objects.requireNonNull(diagnosticViews, "diagnosticViews");
        List<DiagnosticView> copy = new ArrayList<>(diagnosticViews.size());
        for (DiagnosticView view : diagnosticViews) {
            if (view == null) {
                throw new IllegalArgumentException("diagnosticViews must not contain null");
            }
            copy.add(view);
        }
        diagnosticViews = List.copyOf(copy);
        if (blockingReason == null) {
            if (!diagnosticViews.isEmpty()) {
                throw new IllegalArgumentException("diagnosticViews must be empty without a blockingReason");
            }
        } else {
            if (diagnosticViews.size() != 1) {
                throw new IllegalArgumentException("a blockingReason requires exactly one DiagnosticView");
            }
            DiagnosticView view = diagnosticViews.get(0);
            if (!view.reasonCode().equals(blockingReason.reasonCode())
                    || !view.taskId().equals(taskId.canonical())
                    || view.severity() != blockingReason.severity()
                    || !view.titleKey().equals(blockingReason.messageKey())
                    || !view.actions().equals(blockingReason.suggestedActions())
                    || !view.fields().equals(blockingReason.evidence())) {
                throw new IllegalArgumentException("DiagnosticView does not match its blockingReason");
            }
        }
    }

    public Optional<TaskBlockReason> blockingReasonOptional() {
        return Optional.ofNullable(blockingReason);
    }
}
