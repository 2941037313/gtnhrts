package com.gtnhrts.rts.architect.build.diag;

import com.gtnhrts.rts.api.blueprint.Severity;
import java.util.Map;

/** Existing C06 codes only: stable kind/severity/repairability mapping, never allocates new codes. */
public final class BuildDiagCodeMap {
    public record Mapping(String code, BuildFindingKind kind, Severity severity, boolean repairable) { }
    private static final Map<String, Mapping> MAP = Map.ofEntries(
            e("012", BuildFindingKind.MISSING, Severity.BLOCKER, true),
            e("013", BuildFindingKind.ORIENTATION, Severity.BLOCKER, true),
            e("014", BuildFindingKind.UNVERIFIED, Severity.WARNING, false),
            e("015", BuildFindingKind.DIMENSION_MISMATCH, Severity.BLOCKER, false),
            e("016", BuildFindingKind.UNLOADED, Severity.WARNING, false),
            e("017", BuildFindingKind.PROTECTION, Severity.BLOCKER, false),
            e("018", BuildFindingKind.PROTECTION, Severity.BLOCKER, false),
            e("019", BuildFindingKind.TARGET_STALE, Severity.BLOCKER, true),
            e("020", BuildFindingKind.INTERRUPTED, Severity.BLOCKER, false),
            e("021", BuildFindingKind.BLOCKED, Severity.BLOCKER, false),
            e("032", BuildFindingKind.BLOCKED, Severity.BLOCKER, false),
            e("033", BuildFindingKind.MATERIAL_SHORTAGE, Severity.BLOCKER, false),
            e("034", BuildFindingKind.RETRY_EXHAUSTED, Severity.BLOCKER, false),
            e("035", BuildFindingKind.PLAN_STALE, Severity.BLOCKER, false));
    private static Map.Entry<String, Mapping> e(String suffix, BuildFindingKind kind, Severity severity,
            boolean repairable) {
        String code = full(suffix);
        return Map.entry(code, new Mapping(code, kind, severity, repairable));
    }
    private BuildDiagCodeMap() { }
    public static String full(String suffix) {
        if (suffix == null || !suffix.matches("[0-9]{3}")) throw new IllegalArgumentException("code suffix");
        return "RTS-BLD-" + suffix;
    }
    public static Mapping mapping(String code) {
        Mapping m = code == null ? null : MAP.get(code);
        if (m == null) throw new IllegalArgumentException("unsupported build diagnostic code");
        return m;
    }
    public static String suffix(String code) {
        Mapping m = mapping(code);
        return m.code().substring(m.code().length() - 3);
    }
    public static Map<String, Mapping> all() { return MAP; }
}
