package com.gtnhrts.rts.autocore.machine;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Diagnostic factory and stable ordering for the machine catalog and station layer. */
public final class MachineDiagnostics {

    public static final String UNAVAILABLE = "RTS-PLAN-002";
    public static final String MISSING_STATION = "RTS-PLAN-004";
    public static final String MISSING_CAPABILITY = "RTS-PLAN-005";
    public static final String KEY_PREFIX = "rts.automation.machine.diag.";

    public static final String UNCOVERED_GROUP = "uncovered_machine_group";
    public static final String LIMIT_EXCEEDED = "limit_exceeded";
    public static final String INVALID_CATALOG = "invalid_catalog";
    public static final String INVALID_MACHINE = "invalid_machine";
    public static final String DUPLICATE_MACHINE = "duplicate_machine";
    public static final String SIGNATURE_CONFLICT = "signature_conflict";
    public static final String CATALOG_LIMIT = "catalog_limit";
    public static final String GROUP_LIMIT = "group_limit";
    public static final String PROVIDER_UNAVAILABLE = "provider_unavailable";
    public static final String UNKNOWN_MACHINE = "unknown_machine";
    public static final String MACHINE_NOT_CLASSIFIED = "machine_not_classified";
    public static final String SCOPE_PARTIAL = "scope_partial";
    public static final String PROBE_FAILED = "probe_failed";
    public static final String PROBE_MISMATCH = "probe_mismatch";
    public static final String UNREADABLE_FIELDS = "unreadable_fields";
    public static final String TIER_OUT_OF_SPEC = "tier_out_of_spec";
    public static final String SPEC_MISMATCH = "spec_mismatch";
    public static final String NOT_POWERED = "not_powered";
    public static final String OBSERVATION_UNVERIFIED = "observation_unverified";
    public static final String MISSING_STATION_REASON = "missing_station";
    public static final String MISSING_CAPABILITY_REASON = "missing_capability";
    public static final String UNAVAILABLE_REASON = "unavailable";

    private static final Comparator<PlanDiagnostic> ORDER = Comparator
            .comparing(PlanDiagnostic::code)
            .thenComparing(PlanDiagnostic::nodeKey)
            .thenComparing(PlanDiagnostic::messageKey)
            .thenComparingInt(d -> d.severity().ordinal())
            .thenComparing(d -> argsCanonical(d.args()));

    private MachineDiagnostics() {
    }

    public static PlanDiagnostic diagnostic(String code, PlanSeverity severity, String reason,
            String nodeKey, Map<String, Object> args) {
        Objects.requireNonNull(code, "code");
        if (!UNAVAILABLE.equals(code) && !MISSING_STATION.equals(code)
                && !MISSING_CAPABILITY.equals(code)) {
            throw new IllegalArgumentException("unsupported machine diagnostic code");
        }
        Objects.requireNonNull(severity, "severity");
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason required");
        }
        String node = nodeKey == null || nodeKey.isBlank() ? "machine" : nodeKey;
        return new PlanDiagnostic(code, severity, KEY_PREFIX + reason,
                cleanArgs(args), -1, node);
    }

    public static PlanDiagnostic issue(PlanSeverity severity, String reason, String nodeKey,
            Map<String, Object> args) {
        return diagnostic(UNAVAILABLE, severity, reason, nodeKey, args);
    }

    public static PlanDiagnostic coverageMissing(String group) {
        return diagnostic(UNAVAILABLE, PlanSeverity.ERROR, UNCOVERED_GROUP, group,
                Map.of("group", group));
    }

    public static PlanDiagnostic missingStation(String nodeKey, Map<String, Object> args) {
        return diagnostic(MISSING_STATION, PlanSeverity.WARN, MISSING_STATION_REASON,
                nodeKey, args);
    }

    public static PlanDiagnostic missingCapability(String nodeKey, Map<String, Object> args) {
        return diagnostic(MISSING_CAPABILITY, PlanSeverity.WARN, MISSING_CAPABILITY_REASON,
                nodeKey, args);
    }

    public static List<PlanDiagnostic> sorted(List<PlanDiagnostic> diagnostics) {
        Objects.requireNonNull(diagnostics, "diagnostics");
        List<PlanDiagnostic> copy = new ArrayList<>();
        for (PlanDiagnostic diagnostic : diagnostics) {
            copy.add(Objects.requireNonNull(diagnostic, "diagnostic"));
        }
        copy.sort(ORDER);
        return Collections.unmodifiableList(copy);
    }

    public static int compare(PlanDiagnostic left, PlanDiagnostic right) {
        return ORDER.compare(left, right);
    }

    static Map<String, Object> cleanArgs(Map<String, Object> args) {
        if (args == null || args.isEmpty()) {
            return Collections.emptyMap();
        }
        TreeMap<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<String, Object> entry : args.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("arg key required");
            }
            Object value = entry.getValue();
            if (!(value instanceof String || value instanceof Integer || value instanceof Boolean)) {
                throw new IllegalArgumentException("args allow only String/Integer/Boolean");
            }
            sorted.put(key, value);
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(sorted));
    }

    public static String argsCanonical(Map<String, Object> args) {
        StringBuilder out = new StringBuilder();
        TreeMap<String, Object> sorted = new TreeMap<>(args);
        for (Map.Entry<String, Object> entry : sorted.entrySet()) {
            Object value = entry.getValue();
            String tag;
            String text;
            if (value instanceof String s) {
                tag = "s";
                text = s;
            } else if (value instanceof Integer i) {
                tag = "i";
                text = Integer.toString(i);
            } else if (value instanceof Boolean b) {
                tag = "b";
                text = Boolean.toString(b);
            } else {
                throw new IllegalArgumentException("unsupported arg type");
            }
            out.append(entry.getKey().length()).append(':').append(entry.getKey())
                    .append('=').append(tag).append(':').append(text.length()).append(':')
                    .append(text).append(';');
        }
        return out.toString();
    }
}
