package com.gtnhrts.rts.architect.blueprint.format;

import com.gtnhrts.rts.api.blueprint.Severity;

public record FormatDiagnostic(String code, Severity severity, String messageKey, String detail) {
    public static final String KEY_PREFIX = "rts.architect.format.diag.";
    public FormatDiagnostic {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("code required");
        if (severity == null) throw new IllegalArgumentException("severity required");
        if (messageKey == null || !messageKey.startsWith(KEY_PREFIX)) {
            throw new IllegalArgumentException("messageKey must use the format diagnostic prefix");
        }
        detail = detail == null ? "" : detail;
        if (detail.length() > 512) detail = detail.substring(0, 512);
    }
    public static FormatDiagnostic of(String code, Severity severity, String reason, String detail) {
        return new FormatDiagnostic(code, severity, KEY_PREFIX + reason, detail);
    }
    public static FormatDiagnostic blocker(String code, String reason, String detail) {
        return of(code, Severity.BLOCKER, reason, detail);
    }
    public static FormatDiagnostic warning(String code, String reason, String detail) {
        return of(code, Severity.WARNING, reason, detail);
    }
    public static FormatDiagnostic info(String code, String reason, String detail) {
        return of(code, Severity.INFO, reason, detail);
    }
}
