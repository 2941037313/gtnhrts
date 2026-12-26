package com.gtnhrts.rts.autocore.transfer.recovery;

import java.util.*;

/** Stable diagnostic key plus bounded scalar arguments; never contains raw stacks or paths. */
public record TransferRecoveryDiagnostic(String code, String messageKey, Map<String,String> args) {
    public TransferRecoveryDiagnostic {
        Objects.requireNonNull(code, "code"); Objects.requireNonNull(messageKey, "messageKey");
        if (!code.matches("RTS-(RES|INT|CORE)-[0-9]{3}")) throw new IllegalArgumentException("code");
        if (!messageKey.startsWith("rts.automation.storage.recovery.") || messageKey.length() > 128) throw new IllegalArgumentException("messageKey");
        LinkedHashMap<String,String> copy = new LinkedHashMap<>();
        for (Map.Entry<String,String> e : Objects.requireNonNull(args, "args").entrySet()) {
            String k = e.getKey(), v = e.getValue();
            if (k == null || !k.matches("[a-z][a-z0-9_]{0,31}") || v == null || v.length() > 160
                    || v.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("diagnostic args");
            copy.put(k, v);
        }
        args = Collections.unmodifiableMap(copy);
    }
}
