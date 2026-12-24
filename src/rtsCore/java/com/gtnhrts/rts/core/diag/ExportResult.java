package com.gtnhrts.rts.core.diag;

public record ExportResult(boolean accepted, String code, String messageKey, String sha256, long bytes,
        int events, int failures, int entries) {}
