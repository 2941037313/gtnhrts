package com.gtnhrts.rts.addons.bees.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Stable diagnostic vocabulary for the optional {@code bees} addon model.
 *
 * <p>Only RTS-BEES-101..110 are defined by P125. Diagnostics never carry world data,
 * player text or raw exception messages; {@code detail} is a bounded, stable token.</p>
 */
public final class BeeDiagnostics {

    public static final String MODULE_ID = "bees";

    /** Optional mod missing or present with a version this build does not support. */
    public static final String OPTIONAL_MOD_UNAVAILABLE = "RTS-BEES-101";
    /** Reflection member missing, inaccessible, type-mismatched or otherwise failed to read. */
    public static final String REFLECTION_DEGRADED = "RTS-BEES-102";
    /** Hive unloaded, not visible, unreadable or of unknown identity. */
    public static final String HIVE_UNREADABLE = "RTS-BEES-103";
    /** Bee species, unit or product identity unknown; never guessed. */
    public static final String IDENTITY_UNKNOWN = "RTS-BEES-104";
    /** Mutation/product rule or its conditions are incomplete; only marks uncertainty. */
    public static final String RULE_INCOMPLETE = "RTS-BEES-105";
    /** No feasible route with the supplied catalog and observed stock. */
    public static final String NO_ROUTE = "RTS-BEES-106";
    /** Consuming/placing would exhaust a protected last source of a species or kind. */
    public static final String LAST_SOURCE_PROTECTED = "RTS-BEES-107";
    /** Hive/stock observation is stale, unusable or internally inconsistent. */
    public static final String SNAPSHOT_STALE = "RTS-BEES-108";
    /** Data/catalog version mismatch; the catalog must be rebuilt and old routes discarded. */
    public static final String CATALOG_VERSION_MISMATCH = "RTS-BEES-109";
    /** Reflection request outside the whitelist, on a non-main thread or otherwise refused. */
    public static final String REFLECTION_REFUSED = "RTS-BEES-110";

    private static final Set<String> CODES = Set.of(
            OPTIONAL_MOD_UNAVAILABLE,
            REFLECTION_DEGRADED,
            HIVE_UNREADABLE,
            IDENTITY_UNKNOWN,
            RULE_INCOMPLETE,
            NO_ROUTE,
            LAST_SOURCE_PROTECTED,
            SNAPSHOT_STALE,
            CATALOG_VERSION_MISMATCH,
            REFLECTION_REFUSED);

    private BeeDiagnostics() {
    }

    /**
     * Availability of a data source or model. Only READY and PARTIAL permit use; DISABLED is an
     * intentional module-configuration state, not an error and never triggers probing/reading.
     */
    public enum SourceStatus {
        READY,
        PARTIAL,
        UNAVAILABLE,
        DISABLED;

        public boolean usable() {
            return this == READY || this == PARTIAL;
        }

        public boolean degraded() {
            return this != READY;
        }
    }

    /** Immutable diagnostic entry; {@code messageKey} is owned by {@code bees.model.lang}. */
    public record BeeDiagnostic(String code, String messageKey, String detail) {

        public BeeDiagnostic {
            Objects.requireNonNull(code, "code");
            if (!CODES.contains(code)) {
                throw new IllegalArgumentException("unknown bees diagnostic code: " + code);
            }
            Objects.requireNonNull(messageKey, "messageKey");
            if (messageKey.isEmpty() || messageKey.length() > 96
                    || !messageKey.startsWith("rts.bees.model.")) {
                throw new IllegalArgumentException("messageKey must be an rts.bees.model.* key");
            }
            detail = detail == null ? "" : detail.trim();
            if (detail.length() > 160) {
                throw new IllegalArgumentException("detail must be at most 160 characters");
            }
            for (int i = 0; i < detail.length(); i++) {
                char c = detail.charAt(i);
                if (c < 0x20 || c == 0x7f) {
                    throw new IllegalArgumentException("detail must not contain control characters");
                }
            }
        }

        public String stableKey() {
            return code + "|" + messageKey + "|" + detail;
        }
    }

    /** Canonical message key for a stable code. */
    public static String messageKeyFor(String code) {
        Objects.requireNonNull(code, "code");
        return switch (code) {
            case OPTIONAL_MOD_UNAVAILABLE -> "rts.bees.model.diag.101";
            case REFLECTION_DEGRADED -> "rts.bees.model.diag.102";
            case HIVE_UNREADABLE -> "rts.bees.model.diag.103";
            case IDENTITY_UNKNOWN -> "rts.bees.model.diag.104";
            case RULE_INCOMPLETE -> "rts.bees.model.diag.105";
            case NO_ROUTE -> "rts.bees.model.diag.106";
            case LAST_SOURCE_PROTECTED -> "rts.bees.model.diag.107";
            case SNAPSHOT_STALE -> "rts.bees.model.diag.108";
            case CATALOG_VERSION_MISMATCH -> "rts.bees.model.diag.109";
            case REFLECTION_REFUSED -> "rts.bees.model.diag.110";
            default -> throw new IllegalArgumentException("unknown bees diagnostic code: " + code);
        };
    }

    public static BeeDiagnostic of(String code, String detail) {
        return new BeeDiagnostic(code, messageKeyFor(code), detail);
    }

    /** Stable, duplicate-free diagnostic list ordered by code, key and detail. */
    public static List<BeeDiagnostic> normalize(Collection<BeeDiagnostic> diagnostics) {
        Objects.requireNonNull(diagnostics, "diagnostics");
        Set<BeeDiagnostic> unique = new LinkedHashSet<>();
        for (BeeDiagnostic diagnostic : diagnostics) {
            unique.add(Objects.requireNonNull(diagnostic, "diagnostic"));
        }
        List<BeeDiagnostic> sorted = new ArrayList<>(unique);
        sorted.sort(Comparator.comparing(BeeDiagnostic::code)
                .thenComparing(BeeDiagnostic::messageKey)
                .thenComparing(BeeDiagnostic::detail));
        return Collections.unmodifiableList(sorted);
    }

    public static List<BeeDiagnostic> append(Collection<BeeDiagnostic> base, BeeDiagnostic... extra) {
        List<BeeDiagnostic> all = new ArrayList<>(Objects.requireNonNull(base, "base"));
        for (BeeDiagnostic diagnostic : extra) {
            if (diagnostic != null) {
                all.add(diagnostic);
            }
        }
        return normalize(all);
    }

    public static boolean contains(Collection<BeeDiagnostic> diagnostics, String code) {
        if (diagnostics == null) {
            return false;
        }
        for (BeeDiagnostic diagnostic : diagnostics) {
            if (diagnostic != null && diagnostic.code().equals(code)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> codes(Collection<BeeDiagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return List.of();
        }
        Set<String> codes = new LinkedHashSet<>();
        for (BeeDiagnostic diagnostic : normalize(diagnostics)) {
            codes.add(diagnostic.code());
        }
        return List.copyOf(codes);
    }
}
