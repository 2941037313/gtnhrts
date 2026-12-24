package com.gtnhrts.rts.api.core;

import java.util.List;
import java.util.Objects;

public record RecoveryReport(
        long observedAtTick,
        List<TaskId> tasksToPause,
        List<TaskId> tasksNeedingAttention,
        List<InstructionId> unconfirmedInstructions,
        List<String> diagnosticCodes) {

    public RecoveryReport {
        tasksToPause = List.copyOf(Objects.requireNonNull(tasksToPause, "tasksToPause"));
        tasksNeedingAttention = List.copyOf(
                Objects.requireNonNull(tasksNeedingAttention, "tasksNeedingAttention"));
        unconfirmedInstructions = List.copyOf(
                Objects.requireNonNull(unconfirmedInstructions, "unconfirmedInstructions"));
        diagnosticCodes = List.copyOf(Objects.requireNonNull(diagnosticCodes, "diagnosticCodes"));
        for (String code : diagnosticCodes) {
            if (code.isEmpty()) {
                throw new IllegalArgumentException("diagnostic code must not be empty");
            }
        }
    }
}
