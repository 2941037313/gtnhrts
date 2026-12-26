package com.gtnhrts.rts.autocore.plan.diag;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Deterministic collector keyed by (code, stageIndex, nodeKey); highest severity wins. */
public final class DiagnosticCollector {
    private record Key(String code, int stageIndex, String nodeKey) { }
    private final Map<Key,PlanDiagnostic> byKey = new LinkedHashMap<>();
    public synchronized DiagnosticCollector add(PlanDiagnostic diagnostic) {
        Objects.requireNonNull(diagnostic, "diagnostic");
        String full = DiagnosticText.normalizeCode(diagnostic.code());
        if (full.equals(diagnostic.code())) addNormalized(diagnostic); else addNormalized(new PlanDiagnostic(full, diagnostic.severity(), diagnostic.messageKey(), diagnostic.args(), diagnostic.stageIndex(), diagnostic.nodeKey()));
        return this;
    }
    public synchronized DiagnosticCollector addAll(Collection<PlanDiagnostic> diagnostics) {
        Objects.requireNonNull(diagnostics, "diagnostics"); for (PlanDiagnostic d : diagnostics) add(d); return this;
    }
    private void addNormalized(PlanDiagnostic d) {
        Key key = new Key(d.code(), d.stageIndex(), d.nodeKey()); PlanDiagnostic old = byKey.get(key);
        if (old == null || better(d, old)) byKey.put(key, d);
    }
    private static boolean better(PlanDiagnostic candidate, PlanDiagnostic old) {
        int severity = Integer.compare(candidate.severity().ordinal(), old.severity().ordinal());
        if (severity != 0) return severity > 0;
        int canonical = canonical(candidate).compareTo(canonical(old));
        if (canonical != 0) return canonical < 0;
        return false;
    }
    public synchronized int size() { return byKey.size(); }
    public synchronized List<PlanDiagnostic> diagnostics() { return sorted(byKey.values()); }
    public static List<PlanDiagnostic> sorted(Collection<PlanDiagnostic> values) {
        List<PlanDiagnostic> copy = new ArrayList<>();
        for (PlanDiagnostic d : Objects.requireNonNull(values, "values")) copy.add(Objects.requireNonNull(d, "diagnostic"));
        copy.sort(ORDER); return List.copyOf(copy);
    }
    private static final Comparator<PlanDiagnostic> ORDER = Comparator
            .comparingInt((PlanDiagnostic d) -> d.severity().ordinal()).reversed()
            .thenComparing(PlanDiagnostic::code)
            .thenComparingInt(PlanDiagnostic::stageIndex)
            .thenComparing(PlanDiagnostic::nodeKey)
            .thenComparing(DiagnosticCollector::canonical);
    private static String canonical(PlanDiagnostic d) {
        StringBuilder out = new StringBuilder(d.messageKey()).append('|').append(PlanExplanation.argsCanonical(safeArgs(d)));
        return out.toString();
    }
    private static Map<String,Object> safeArgs(PlanDiagnostic d) {
        try { return PlanExplanation.frozenArgs(d.args()); } catch (RuntimeException unsupported) { return Map.of(); }
    }
}
