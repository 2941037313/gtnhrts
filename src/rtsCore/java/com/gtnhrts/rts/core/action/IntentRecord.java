package com.gtnhrts.rts.core.action;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.InstructionStatus;
import com.gtnhrts.rts.api.core.TaskId;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One immutable instruction-journal record. {@code args} and {@code policy} exist only on INTENT;
 * evidence is bounded and carries only confirmed facts.
 */
public record IntentRecord(
        int formatVersion,
        long seq,
        IntentRecordKind kind,
        InstructionId instructionId,
        TaskId taskId,
        long taskRevision,
        String handlerKind,
        Map<String, String> args,
        InstructionPolicy policy,
        InstructionStatus status,
        String code,
        String messageKey,
        Map<String, String> evidence,
        long observedAtTick,
        long recordedAtTick) {

    public static final int FORMAT_VERSION = 1;
    public static final int MAX_EVIDENCE_ENTRIES = 32;
    public static final int MAX_KEY_LENGTH = 64;
    public static final int MAX_VALUE_LENGTH = 512;
    private static final String CODE_PATTERN = "RTS-[A-Z][A-Z0-9]*-[0-9]{3}";

    public IntentRecord {
        if (formatVersion != FORMAT_VERSION) {
            throw new IllegalArgumentException("formatVersion must be 1");
        }
        if (seq < 0) {
            throw new IllegalArgumentException("seq must be >= 0");
        }
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(instructionId, "instructionId");
        Objects.requireNonNull(taskId, "taskId");
        if (taskRevision < 0) {
            throw new IllegalArgumentException("taskRevision must be >= 0");
        }
        Objects.requireNonNull(handlerKind, "handlerKind");
        if (handlerKind.isEmpty()) {
            throw new IllegalArgumentException("handlerKind must not be empty");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(messageKey, "messageKey");
        evidence = copyMap(evidence, "evidence", MAX_EVIDENCE_ENTRIES);
        if (observedAtTick < 0 || recordedAtTick < 0) {
            throw new IllegalArgumentException("observedAtTick and recordedAtTick must be >= 0");
        }
        switch (kind) {
            case INTENT -> {
                if (args == null || policy == null) {
                    throw new IllegalArgumentException("INTENT requires args and policy");
                }
                args = copyMap(args, "args", Integer.MAX_VALUE);
                requireStatus(status == InstructionStatus.INTENT, "INTENT status");
                requireEmpty(code, messageKey, evidence);
            }
            case DISPATCH -> {
                requireNoInstructionPayload(args, policy);
                requireStatus(status == InstructionStatus.RUN, "DISPATCH status");
                requireEmpty(code, messageKey, evidence);
            }
            case RECEIPT -> {
                requireNoInstructionPayload(args, policy);
                requireStatus(status == InstructionStatus.RUN, "RECEIPT status");
                if (!code.isEmpty() || evidence.isEmpty()) {
                    throw new IllegalArgumentException("RECEIPT needs evidence and no error code");
                }
            }
            case RESULT -> {
                requireNoInstructionPayload(args, policy);
                if (!status.isTerminal()) {
                    throw new IllegalArgumentException("RESULT requires a terminal status");
                }
                if (evidence.isEmpty()) {
                    throw new IllegalArgumentException("RESULT requires confirmed evidence");
                }
                if ((status == InstructionStatus.FAILED || status == InstructionStatus.UNCERTAIN)
                        && (!code.matches(CODE_PATTERN) || !messageKey.startsWith("rts."))) {
                    throw new IllegalArgumentException("FAILED/UNCERTAIN RESULT needs RTS code and rts.* key");
                }
            }
            default -> throw new IllegalArgumentException("unsupported intent record kind");
        }
    }

    private void requireNoInstructionPayload(Map<String, String> args, InstructionPolicy policy) {
        if (args != null || policy != null) {
            throw new IllegalArgumentException("only INTENT may carry args and policy");
        }
    }

    private static void requireStatus(boolean valid, String message) {
        if (!valid) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requireEmpty(String code, String messageKey, Map<String, String> evidence) {
        if (!code.isEmpty() || !messageKey.isEmpty() || !evidence.isEmpty()) {
            throw new IllegalArgumentException("record kind carries no code, messageKey or evidence");
        }
    }

    private static Map<String, String> copyMap(Map<String, String> source, String name, int maxEntries) {
        Objects.requireNonNull(source, name);
        if (source.size() > maxEntries) {
            throw new IllegalArgumentException(name + " has too many entries");
        }
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            String key = Objects.requireNonNull(entry.getKey(), name + " key");
            String value = Objects.requireNonNull(entry.getValue(), name + " value");
            if (key.isEmpty() || key.length() > MAX_KEY_LENGTH) {
                throw new IllegalArgumentException(name + " key length is invalid");
            }
            if (value.isEmpty() || value.length() > MAX_VALUE_LENGTH) {
                throw new IllegalArgumentException(name + " value length is invalid");
            }
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }

    /** Creates the initial INTENT record; seq 0 asks the log to allocate the next sequence. */
    public static IntentRecord intent(long seq, Instruction instruction, long taskRevision, long tick) {
        Objects.requireNonNull(instruction, "instruction");
        return new IntentRecord(FORMAT_VERSION, seq, IntentRecordKind.INTENT, instruction.id(),
                instruction.taskId(), taskRevision, instruction.kind(), instruction.args(),
                instruction.policy(), InstructionStatus.INTENT, "", "", Collections.emptyMap(), tick, tick);
    }

    public static IntentRecord dispatch(long seq, IntentRecord intent, long observedAtTick, long recordedAtTick) {
        Objects.requireNonNull(intent, "intent");
        requireIntent(intent);
        return new IntentRecord(FORMAT_VERSION, seq, IntentRecordKind.DISPATCH, intent.instructionId(),
                intent.taskId(), intent.taskRevision(), intent.handlerKind(), null, null,
                InstructionStatus.RUN, "", "", Collections.emptyMap(), observedAtTick, recordedAtTick);
    }

    public static IntentRecord receipt(long seq, IntentRecord intent, InstructionResult result, long recordedAtTick) {
        Objects.requireNonNull(intent, "intent");
        Objects.requireNonNull(result, "result");
        requireIntent(intent);
        requireResultBelongsTo(intent, result);
        if (result.status() != InstructionStatus.RUN || result.evidence().isEmpty()) {
            throw new IllegalArgumentException("RECEIPT requires a RUN result with evidence");
        }
        return new IntentRecord(FORMAT_VERSION, seq, IntentRecordKind.RECEIPT, intent.instructionId(),
                intent.taskId(), intent.taskRevision(), intent.handlerKind(), null, null, result.status(),
                result.code(), result.messageKey(), result.evidence(), result.observedAtTick(), recordedAtTick);
    }

    public static IntentRecord result(long seq, IntentRecord intent, InstructionResult result, long recordedAtTick) {
        Objects.requireNonNull(intent, "intent");
        Objects.requireNonNull(result, "result");
        requireIntent(intent);
        requireResultBelongsTo(intent, result);
        if (!result.status().isTerminal()) {
            throw new IllegalArgumentException("RESULT requires a terminal InstructionResult");
        }
        return new IntentRecord(FORMAT_VERSION, seq, IntentRecordKind.RESULT, intent.instructionId(),
                intent.taskId(), intent.taskRevision(), intent.handlerKind(), null, null, result.status(),
                result.code(), result.messageKey(), result.evidence(), result.observedAtTick(), recordedAtTick);
    }

    private static void requireIntent(IntentRecord record) {
        if (record.kind() != IntentRecordKind.INTENT) {
            throw new IllegalArgumentException("factory requires an INTENT record");
        }
    }

    private static void requireResultBelongsTo(IntentRecord intent, InstructionResult result) {
        if (!intent.instructionId().equals(result.instructionId())) {
            throw new IllegalArgumentException("result belongs to another instruction");
        }
    }

    /** Converts a RESULT/RECEIPT record back to the API result value. */
    public InstructionResult toInstructionResult() {
        if (kind != IntentRecordKind.RESULT && kind != IntentRecordKind.RECEIPT) {
            throw new IllegalStateException("only RECEIPT/RESULT records carry an InstructionResult");
        }
        return new InstructionResult(instructionId, status, code, messageKey, evidence, observedAtTick);
    }

    /** Rebuilds the instruction for replay; only INTENT records have enough information. */
    public Instruction toInstruction() {
        if (kind != IntentRecordKind.INTENT) {
            throw new IllegalStateException("only INTENT records carry an Instruction");
        }
        return new Instruction(instructionId, taskId, handlerKind, args, policy);
    }
}
