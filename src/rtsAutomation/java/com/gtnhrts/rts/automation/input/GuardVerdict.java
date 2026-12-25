package com.gtnhrts.rts.automation.input;

/** Result of a guard check; denied verdicts always carry a frozen RTS-INT code and message key. */
public record GuardVerdict(boolean allowed, String code, String messageKey) {
    public GuardVerdict {
        if (allowed) {
            if (code != null || messageKey != null) {
                throw new IllegalArgumentException("allowed verdict must not carry an error");
            }
        } else {
            if (code == null || messageKey == null) {
                throw new IllegalArgumentException("denied verdict requires code and message key");
            }
            String expected = InputBridgeDiagnostics.messageKeyFor(code);
            if (!expected.equals(messageKey)) {
                throw new IllegalArgumentException("message key does not match code");
            }
        }
    }

    public static GuardVerdict allow() {
        return new GuardVerdict(true, null, null);
    }

    public static GuardVerdict deny(String code) {
        return new GuardVerdict(false, code, InputBridgeDiagnostics.messageKeyFor(code));
    }
}
