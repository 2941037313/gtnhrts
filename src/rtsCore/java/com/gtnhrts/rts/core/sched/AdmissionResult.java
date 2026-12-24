package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.InstructionResult;
import java.util.Objects;

public record AdmissionResult(boolean accepted, String code, String messageKey, InstructionResult result) {
    public AdmissionResult {
        if (accepted) {
            Objects.requireNonNull(result, "accepted result");
        } else if (code == null || code.isEmpty() || messageKey == null || messageKey.isEmpty()) {
            throw new IllegalArgumentException("rejected admission requires code and messageKey");
        }
    }
    public static AdmissionResult accepted(InstructionResult result) {
        return new AdmissionResult(true, null, null, Objects.requireNonNull(result, "result"));
    }
    public static AdmissionResult rejected(String code, String messageKey) {
        return new AdmissionResult(false, code, messageKey, null);
    }
}
