package com.gtnhrts.rts.automation.recipe.other;

public record OtherSourceStatus(String sourceId, boolean available, String reason,
        OtherSourceTable.ApiMode apiMode, String verification) {
    public OtherSourceStatus {
        if (sourceId == null || sourceId.isBlank()) throw new IllegalArgumentException("sourceId required");
        if (reason == null) throw new IllegalArgumentException("reason must not be null");
        if (apiMode == null) throw new IllegalArgumentException("apiMode required");
        if (verification == null) throw new IllegalArgumentException("verification must not be null");
    }
    public static OtherSourceStatus available(String sourceId, OtherSourceTable.ApiMode apiMode,
            String verification) {
        return new OtherSourceStatus(sourceId, true, "available", apiMode, verification);
    }
    public static OtherSourceStatus unavailable(String sourceId, OtherSourceTable.ApiMode apiMode,
            String reason, String verification) {
        return new OtherSourceStatus(sourceId, false, reason, apiMode, verification);
    }
}
