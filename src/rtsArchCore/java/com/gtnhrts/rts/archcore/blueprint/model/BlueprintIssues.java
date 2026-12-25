package com.gtnhrts.rts.archcore.blueprint.model;

import com.gtnhrts.rts.api.blueprint.BlueprintIssue;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.Severity;
import java.util.ArrayList;
import java.util.List;

/** Frozen RTS-BLD selectors, warning tokens and additive issue construction helpers. */
public final class BlueprintIssues {
    public static final String ANCHOR_OUT_OF_BOUNDS = "RTS-BLD-001";
    public static final String UNSUPPORTED_STATE = "RTS-BLD-002";
    public static final String BOUNDS_INVALID = "RTS-BLD-006";
    public static final String LIMIT_EXCEEDED = "RTS-BLD-007";
    public static final String FORMAT_UNSUPPORTED = "RTS-BLD-008";
    public static final String MODEL_CORRUPT = "RTS-BLD-009";
    public static final String FORMAT_TOO_NEW = "RTS-BLD-010";
    public static final String BLOCK_MISSING = "RTS-BLD-011";
    public static final String WARN_BE_FIELD_DROPPED = "WARN_BE_FIELD_DROPPED";
    public static final String WARN_BE_UNAVAILABLE = "WARN_BE_UNAVAILABLE";
    public static final String WARN_LEGACY_MIGRATED = "WARN_LEGACY_MIGRATED";
    public static final String WARN_ENTITIES_IGNORED = "WARN_ENTITIES_IGNORED";
    public static final String WARN_ANCHOR_DEFAULTED = "WARN_ANCHOR_DEFAULTED";
    public static final String WARN_ROLE_DEFAULTED = "WARN_ROLE_DEFAULTED";
    public static final String WARN_OVERLAP_ALLOWED = "WARN_OVERLAP_ALLOWED";
    public static final String WARN_CONFIG_UNREADABLE = "WARN_CONFIG_UNREADABLE";
    public static final String WARN_MATERIAL_IGNORED = "WARN_MATERIAL_IGNORED";
    public static final String WARN_REGION_OVERLAP = "WARN_REGION_OVERLAP";
    public static final String WARN_OPTIONAL_KEPT = "WARN_OPTIONAL_KEPT";
    public static final List<String> WARNING_TOKENS = List.of(WARN_BE_FIELD_DROPPED, WARN_BE_UNAVAILABLE,
            WARN_LEGACY_MIGRATED, WARN_ENTITIES_IGNORED, WARN_ANCHOR_DEFAULTED, WARN_ROLE_DEFAULTED,
            WARN_OVERLAP_ALLOWED, WARN_CONFIG_UNREADABLE, WARN_MATERIAL_IGNORED, WARN_REGION_OVERLAP, WARN_OPTIONAL_KEPT);
    private BlueprintIssues() { }
    public static BlueprintIssue issue(String code, GridPos local, Severity severity, String detail) {
        return new BlueprintIssue(code, java.util.Optional.ofNullable(local), severity, detail == null ? "" : detail);
    }
    public static BlueprintIssue blocker(String code, GridPos local, String detail) { return issue(code, local, Severity.BLOCKER, detail); }
    public static BlueprintIssue warning(String token, GridPos local, String detail) { return issue(token, local, Severity.WARNING, detail); }
    public static BlueprintIssue info(String token, GridPos local, String detail) { return issue(token, local, Severity.INFO, detail); }
    public static BlueprintIssue droppedField(GridPos local, String fieldName) { return warning(WARN_BE_FIELD_DROPPED, local, fieldName); }
    public static boolean isWarningToken(String code) { return WARNING_TOKENS.contains(code); }
    public static boolean isBlocking(BlueprintIssue issue) { return issue != null && issue.severity() == Severity.BLOCKER && issue.code().startsWith("RTS-BLD-"); }
    public static List<BlueprintIssue> onlyBlocking(Iterable<BlueprintIssue> issues) { List<BlueprintIssue> out = new ArrayList<>(); for (BlueprintIssue i : issues) if (isBlocking(i)) out.add(i); return List.copyOf(out); }
    public static List<String> warningCodes(Iterable<BlueprintIssue> issues) { List<String> out = new ArrayList<>(); for (BlueprintIssue i : issues) if (i.severity() == Severity.WARNING && isWarningToken(i.code()) && !out.contains(i.code())) out.add(i.code()); return List.copyOf(out); }
}
