package com.gtnhrts.rts.autocore.transfer.recovery;

import java.util.*;

/** Per-step reconciliation result, including never-retried unknown residual. */
public record TransferStepVerdict(int stepIndex, StepReconciliation state, long requested, long confirmed, long lost,
        long unconfirmed, long retryable, String diagnosticCode, Map<String,String> evidence) {
    public TransferStepVerdict {
        if (stepIndex < 0 || state == null || requested < 0 || confirmed < 0 || lost < 0 || unconfirmed < 0 || retryable < 0)
            throw new IllegalArgumentException("verdict bounds");
        if (requested != confirmed + lost + unconfirmed + retryable) throw new IllegalArgumentException("verdict accounting");
        if (diagnosticCode != null && !diagnosticCode.matches("RTS-(RES|INT|CORE)-[0-9]{3}")) throw new IllegalArgumentException("diagnostic code");
        LinkedHashMap<String,String> copy = new LinkedHashMap<>();
        for (Map.Entry<String,String> e : Objects.requireNonNull(evidence, "evidence").entrySet()) {
            String k = e.getKey(), v = e.getValue();
            if (k == null || !k.matches("[a-z][a-z0-9_]{0,47}") || v == null || v.length() > 160
                    || v.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("unsafe verdict evidence");
            copy.put(k, v);
        }
        evidence = Collections.unmodifiableMap(copy);
    }
}
