package com.gtnhrts.rts.core.action;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Pure replay validation of append-only instruction journal records. */
public final class IntentReplay {

    private static final String INVALID_KEY = "rts.core.action.replay.invalid";
    private final List<IntentRecord> records;
    private final List<ReplayedInstruction> instructions;

    private IntentReplay(List<IntentRecord> records, List<ReplayedInstruction> instructions) {
        this.records = records;
        this.instructions = instructions;
    }

    public static IntentReplay of(List<IntentRecord> records) {
        Objects.requireNonNull(records, "records");
        List<IntentRecord> copy = new ArrayList<>();
        for (int index = 0; index < records.size(); index++) {
            IntentRecord record = Objects.requireNonNull(records.get(index), "record");
            if (record.seq() != (long) index + 1L) {
                throw invalid("nonContiguousSequence");
            }
            copy.add(record);
        }
        List<IntentRecord> frozen = List.copyOf(copy);
        List<ReplayedInstruction> instructions = new ArrayList<>();
        Set<InstructionId> finished = new HashSet<>();
        int start = 0;
        while (start < frozen.size()) {
            IntentRecord first = frozen.get(start);
            if (first.kind() != IntentRecordKind.INTENT) {
                throw invalid("missingIntent");
            }
            InstructionId id = first.instructionId();
            if (!finished.add(id)) {
                throw invalid("interleavedInstruction");
            }
            int end = start + 1;
            while (end < frozen.size() && frozen.get(end).instructionId().equals(id)) {
                end++;
            }
            instructions.add(replayOne(frozen.subList(start, end)));
            start = end;
        }
        return new IntentReplay(frozen, List.copyOf(instructions));
    }

    private static ReplayedInstruction replayOne(List<IntentRecord> group) {
        IntentRecord first = group.get(0);
        Instruction instruction = first.toInstruction();
        long taskRevision = first.taskRevision();
        Stage stage = Stage.INTENT;
        InstructionResult lastResult = null;
        List<InstructionResult> receipts = new ArrayList<>();
        for (int i = 1; i < group.size(); i++) {
            IntentRecord record = group.get(i);
            if (!record.taskId().equals(first.taskId())
                    || record.taskRevision() != taskRevision
                    || !record.handlerKind().equals(first.handlerKind())) {
                throw invalid("ownershipMismatch");
            }
            switch (record.kind()) {
                case INTENT -> throw invalid("duplicateIntent");
                case DISPATCH -> {
                    if (stage != Stage.INTENT) {
                        throw invalid("duplicateOrLateDispatch");
                    }
                    stage = Stage.DISPATCHED;
                }
                case RECEIPT -> {
                    if (stage != Stage.DISPATCHED) {
                        throw invalid("receiptWithoutDispatchOrAfterTerminal");
                    }
                    receipts.add(record.toInstructionResult());
                }
                case RESULT -> {
                    InstructionResult result = record.toInstructionResult();
                    if (stage == Stage.INTENT) {
                        // INTENT-only recovery closes with CANCELLED(unsent); no handler was called.
                        if (result.status() == InstructionStatus.CANCELLED) {
                            stage = Stage.TERMINAL;
                            lastResult = result;
                            break;
                        }
                        throw invalid("resultBeforeDispatch");
                    }
                    if (stage == Stage.TERMINAL) {
                        throw invalid("lateResultAfterTerminal");
                    }
                    if (result.status() == InstructionStatus.UNCERTAIN) {
                        if (stage == Stage.UNCERTAIN) {
                            throw invalid("duplicateUncertainResult");
                        }
                        stage = Stage.UNCERTAIN;
                        lastResult = result;
                    } else if (result.status().isConfirmed()) {
                        stage = Stage.TERMINAL;
                        lastResult = result;
                    } else {
                        throw invalid("invalidResultStatus");
                    }
                }
                default -> throw invalid("unknownRecordKind");
            }
        }
        JournalPhase phase = switch (stage) {
            case INTENT -> JournalPhase.UNSENT;
            case DISPATCHED -> JournalPhase.DISPATCHED;
            case UNCERTAIN -> JournalPhase.UNCERTAIN;
            case TERMINAL -> JournalPhase.TERMINAL;
        };
        return new ReplayedInstruction(instruction, taskRevision, phase, lastResult, receipts);
    }

    private enum Stage {
        INTENT,
        DISPATCHED,
        UNCERTAIN,
        TERMINAL
    }

    private static IntentLogException invalid(String reason) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("operation", "replay");
        fields.put("reason", reason);
        return new IntentLogException(ActionCodes.RECONCILE_FAILED, INVALID_KEY, fields);
    }

    /** All records in validated journal order. */
    public List<IntentRecord> records() {
        return records;
    }

    /** All reconstructed instructions in first-appearance order. */
    public List<ReplayedInstruction> instructions() {
        return instructions;
    }

    /** Potentially sent instructions without a confirmed terminal result: DISPATCHED or UNCERTAIN. */
    public List<ReplayedInstruction> unconfirmed() {
        List<ReplayedInstruction> result = new ArrayList<>();
        for (ReplayedInstruction instruction : instructions) {
            if (instruction.phase() == JournalPhase.DISPATCHED
                    || instruction.phase() == JournalPhase.UNCERTAIN) {
                result.add(instruction);
            }
        }
        return List.copyOf(result);
    }

    public List<InstructionId> unconfirmedIds() {
        List<InstructionId> ids = new ArrayList<>();
        for (ReplayedInstruction instruction : unconfirmed()) {
            ids.add(instruction.instruction().id());
        }
        return List.copyOf(ids);
    }

    public List<ReplayedInstruction> instructions(JournalPhase phase) {
        Objects.requireNonNull(phase, "phase");
        List<ReplayedInstruction> result = new ArrayList<>();
        for (ReplayedInstruction instruction : instructions) {
            if (instruction.phase() == phase) {
                result.add(instruction);
            }
        }
        return List.copyOf(result);
    }
}
