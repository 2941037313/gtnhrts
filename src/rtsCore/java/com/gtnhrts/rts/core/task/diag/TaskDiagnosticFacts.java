package com.gtnhrts.rts.core.task.diag;

import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.diag.DiagnosticField;
import com.gtnhrts.rts.api.nav.ControlOwner;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Read-only facts collected by an adapter in the same tick. The record validates shape and
 * collection immutability; the assembler additionally validates consistency with the TaskView.
 */
public record TaskDiagnosticFacts(
        long observedAtTick,
        long stateSinceTick,
        long lastProgressTick,
        ControlOwner controlOwner,
        int queueAhead,
        boolean singleActionGateBusy,
        InstructionStatus activeInstructionStatus,
        String activeInstructionCode,
        String activeInstructionMessageKey,
        List<DiagnosticField> activeInstructionEvidence,
        String awaitReasonKey,
        long awaitWakeAtTick,
        RecoveryReport recovery,
        List<DiagnosticField> extraEvidence) {

    public TaskDiagnosticFacts {
        if (observedAtTick < 0L || stateSinceTick < 0L || lastProgressTick < 0L) {
            throw new IllegalArgumentException("observed ticks must be >= 0");
        }
        if (stateSinceTick > observedAtTick || lastProgressTick > observedAtTick) {
            throw new IllegalArgumentException("stateSinceTick/lastProgressTick must not exceed observedAtTick");
        }
        if (queueAhead < 0) {
            throw new IllegalArgumentException("queueAhead must be >= 0");
        }
        if (awaitWakeAtTick < 0L) {
            throw new IllegalArgumentException("awaitWakeAtTick must be >= 0");
        }
        Objects.requireNonNull(activeInstructionCode, "activeInstructionCode");
        Objects.requireNonNull(activeInstructionMessageKey, "activeInstructionMessageKey");
        activeInstructionEvidence = copyEvidence(activeInstructionEvidence, "activeInstructionEvidence");
        extraEvidence = copyEvidence(extraEvidence, "extraEvidence");
        if (activeInstructionStatus == null) {
            if (!activeInstructionEvidence.isEmpty() || !activeInstructionCode.isEmpty()
                    || !activeInstructionMessageKey.isEmpty()) {
                throw new IllegalArgumentException("instruction code/messageKey/evidence require a non-null status");
            }
        }
        if (recovery != null) {
            if (recovery.observedAtTick() < 0L || recovery.observedAtTick() > observedAtTick) {
                throw new IllegalArgumentException("recovery.observedAtTick must be in [0, observedAtTick]");
            }
        }
    }

    private static List<DiagnosticField> copyEvidence(List<DiagnosticField> source, String name) {
        Objects.requireNonNull(source, name);
        List<DiagnosticField> copy = new ArrayList<>(source.size());
        for (DiagnosticField field : source) {
            if (field == null) {
                throw new IllegalArgumentException(name + " must not contain null");
            }
            TaskBlockReason.requireKey(field.key());
            copy.add(field);
        }
        return List.copyOf(copy);
    }
}
