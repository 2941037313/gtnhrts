package com.gtnhrts.rts.addons.seed;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Privacy helpers shared by seed diagnostics and tests. The package never puts raw seed text or
 * seed numbers in diagnostics, candidate objects, reports, exceptions or persistent records.
 */
public final class SeedPrivacy {

    public static final String REDACTED = "[REDACTED]";
    public static final String REDACTED_INPUT = "SeedInput[REDACTED]";
    /** The only diagnostic field names allowed by P120. */
    public static final Set<String> DIAGNOSTIC_FIELD_NAMES = Set.of(
            "reason", "modelId", "modelVersion", "dimension", "count", "limit");

    private SeedPrivacy() {
    }

    /** Replaces exact occurrences of supplied secrets in a diagnostic string; null stays null. */
    public static String redactText(String text, String... secrets) {
        if (text == null) {
            return null;
        }
        String redacted = text;
        if (secrets != null) {
            for (String secret : secrets) {
                if (secret != null && !secret.isEmpty()) {
                    redacted = redacted.replace(secret, REDACTED);
                }
            }
        }
        return redacted;
    }

    /**
     * Keeps only the six whitelisted diagnostic fields with stable, non-secret-shaped values.
     * Anything else is dropped. The returned map is immutable and may be empty.
     */
    public static Map<String, String> safeDiagnosticFields(Map<String, String> fields) {
        if (fields == null || fields.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<String, String> safe = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (!DIAGNOSTIC_FIELD_NAMES.contains(key) || value == null) {
                continue;
            }
            String cleaned = safeValue(key, value);
            if (cleaned != null) {
                safe.put(key, cleaned);
            }
        }
        return Collections.unmodifiableMap(safe);
    }

    /** Safe textual description of an input; never consults its numeric field. */
    public static String describeInput(SeedInput input) {
        return REDACTED_INPUT;
    }

    /** Safe textual description of an opaque candidate id (random, never the seed). */
    public static String describeCandidate(SeedCandidate candidate) {
        Objects.requireNonNull(candidate, "candidate");
        return "SeedCandidate[id=" + candidate.candidateId() + ",hits=" + candidate.hits()
                + ",misses=" + candidate.misses() + ",pending=" + candidate.pending()
                + ",rank=" + candidate.rank() + "]";
    }

    private static String safeValue(String key, String value) {
        switch (key) {
            case "reason":
                return value.matches("SEED\\.[A-Z][A-Z0-9_.]{0,63}") ? value : null;
            case "modelId":
            case "modelVersion":
                return value.matches("[A-Za-z0-9._:@+-]{1,64}") ? value : null;
            case "dimension":
                try {
                    safeInt(value);
                    return Integer.toString(Integer.parseInt(value));
                } catch (RuntimeException invalid) {
                    return null;
                }
            case "count":
            case "limit":
                try {
                    long parsed = Long.parseLong(value);
                    return parsed >= 0 && parsed <= Integer.MAX_VALUE ? Long.toString(parsed) : null;
                } catch (RuntimeException invalid) {
                    return null;
                }
            default:
                return null;
        }
    }

    private static void safeInt(String value) {
        if (!value.matches("-?\\d{1,10}")) {
            throw new IllegalArgumentException("not an integer");
        }
    }
}
