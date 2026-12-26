package com.gtnhrts.rts.addons.exploration.mining;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Desensitized diagnostics: dimension/reason/count/limit only; never seeds, coordinates or inventories. */
public final class MiningDiagnostics {
    public static final String PREFIX = "EXPLORATION.MINING.";
    private static final Set<String> ARG_KEYS = Set.of("dimension", "reason", "count", "limit");

    public record Diagnostic(String reasonCode, String messageKey, Map<String, String> args) {
        public Diagnostic {
            Objects.requireNonNull(reasonCode, "reasonCode");
            Objects.requireNonNull(messageKey, "messageKey");
            args = Collections.unmodifiableMap(new LinkedHashMap<>(Objects.requireNonNull(args, "args")));
            if (!reasonCode.startsWith(PREFIX)) throw new IllegalArgumentException("reasonCode prefix");
            if (messageKey.isBlank()) throw new IllegalArgumentException("messageKey");
            for (Map.Entry<String, String> entry : args.entrySet()) {
                if (!ARG_KEYS.contains(entry.getKey()) || entry.getValue() == null) {
                    throw new IllegalArgumentException("diagnostic arg key is not allowed");
                }
            }
        }
    }

    private MiningDiagnostics() {
    }

    public static String reasonCode(MiningStopReason reason) {
        Objects.requireNonNull(reason, "reason");
        return PREFIX + reason.name();
    }

    public static String messageKey(MiningStopReason reason) {
        Objects.requireNonNull(reason, "reason");
        return "rts.exploration.mining.reason." + reason.name().toLowerCase(java.util.Locale.ROOT);
    }

    public static Diagnostic of(MiningStopReason reason, int dimension, int count, int limit) {
        Objects.requireNonNull(reason, "reason");
        LinkedHashMap<String, String> args = new LinkedHashMap<>();
        args.put("dimension", Integer.toString(dimension));
        args.put("reason", reason.name());
        args.put("count", Integer.toString(count));
        args.put("limit", Integer.toString(limit));
        return new Diagnostic(reasonCode(reason), messageKey(reason), args);
    }
}
