package com.gtnhrts.rts.core.action;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import java.util.List;
import java.util.Objects;

/** Read-only reconstruction of one instruction from its journal records. */
public record ReplayedInstruction(
        Instruction instruction,
        long taskRevision,
        JournalPhase phase,
        InstructionResult lastResult,
        List<InstructionResult> receipts) {

    public ReplayedInstruction {
        Objects.requireNonNull(instruction, "instruction");
        if (taskRevision < 0) {
            throw new IllegalArgumentException("taskRevision must be >= 0");
        }
        Objects.requireNonNull(phase, "phase");
        receipts = List.copyOf(Objects.requireNonNull(receipts, "receipts"));
        for (InstructionResult receipt : receipts) {
            Objects.requireNonNull(receipt, "receipt");
            if (receipt.status() != InstructionStatus.RUN || receipt.evidence().isEmpty()) {
                throw new IllegalArgumentException("receipts must be RUN results with evidence");
            }
            if (!receipt.instructionId().equals(instruction.id())) {
                throw new IllegalArgumentException("receipt belongs to another instruction");
            }
        }
        if (lastResult != null && !lastResult.instructionId().equals(instruction.id())) {
            throw new IllegalArgumentException("lastResult belongs to another instruction");
        }
        switch (phase) {
            case UNSENT -> {
                if (lastResult != null || !receipts.isEmpty()) {
                    throw new IllegalArgumentException("UNSENT carries neither result nor receipts");
                }
            }
            case DISPATCHED -> {
                if (lastResult != null) {
                    throw new IllegalArgumentException("DISPATCHED carries no terminal result");
                }
            }
            case UNCERTAIN -> {
                if (lastResult == null || lastResult.status() != InstructionStatus.UNCERTAIN) {
                    throw new IllegalArgumentException("UNCERTAIN phase needs an UNCERTAIN result");
                }
            }
            case TERMINAL -> {
                if (lastResult == null || !lastResult.status().isConfirmed()) {
                    throw new IllegalArgumentException("TERMINAL phase needs a confirmed terminal result");
                }
            }
            default -> throw new IllegalArgumentException("unknown journal phase");
        }
    }
}
