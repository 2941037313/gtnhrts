package com.gtnhrts.rts.api.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

public record InstructionResult(
        InstructionId instructionId,
        InstructionStatus status,
        String code,
        String messageKey,
        Map<String, String> evidence,
        long observedAtTick) {

    public InstructionResult {
        Objects.requireNonNull(instructionId, "instructionId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(messageKey, "messageKey");
        evidence = copyEvidence(evidence);
        if (status == InstructionStatus.INTENT) {
            throw new IllegalArgumentException("InstructionResult status must be RUN or terminal");
        }
        if (status == InstructionStatus.RUN) {
            if (!code.isEmpty()) {
                throw new IllegalArgumentException("RUN result code must be empty");
            }
        } else if (status == InstructionStatus.FAILED || status == InstructionStatus.UNCERTAIN) {
            if (code.isEmpty() || messageKey.isEmpty()) {
                throw new IllegalArgumentException("FAILED/UNCERTAIN result needs non-empty code and messageKey");
            }
        }
        if ((status == InstructionStatus.COMPLETED || status == InstructionStatus.PARTIAL
                || status == InstructionStatus.FAILED || status == InstructionStatus.UNCERTAIN)
                && evidence.isEmpty()) {
            throw new IllegalArgumentException("confirmed or uncertain terminal result needs evidence");
        }
    }

    private static Map<String, String> copyEvidence(Map<String, String> source) {
        Objects.requireNonNull(source, "evidence");
        LinkedHashMap<String, String> copy = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            copy.put(Objects.requireNonNull(entry.getKey(), "evidence key"),
                    Objects.requireNonNull(entry.getValue(), "evidence value"));
        }
        return Collections.unmodifiableMap(copy);
    }

    public static InstructionResult running(InstructionId id, String messageKey, long tick) {
        return new InstructionResult(id, InstructionStatus.RUN, "", messageKey,
                Collections.<String, String>emptyMap(), tick);
    }

    public static InstructionResult terminal(
            InstructionId id,
            InstructionStatus s,
            String code,
            String key,
            Map<String, String> evidence,
            long tick) {
        Objects.requireNonNull(s, "status");
        if (!s.isTerminal()) {
            throw new IllegalArgumentException("terminal result requires a terminal status");
        }
        return new InstructionResult(id, s, code, key, evidence, tick);
    }
}
