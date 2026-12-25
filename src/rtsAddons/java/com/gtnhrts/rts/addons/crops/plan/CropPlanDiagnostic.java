package com.gtnhrts.rts.addons.crops.plan;

import java.util.Objects;

/** Stable diagnostic tuple; details are tokens/ids, never localised display text. */
public record CropPlanDiagnostic(String code, String messageKey, String detail) {
    public static final String FIELD_UNAVAILABLE = "CROPS.PLAN.FIELD_UNAVAILABLE";
    public static final String MISSING_PARENT = "CROPS.PLAN.MISSING_PARENT";
    public static final String MISSING_ROUTE = "CROPS.PLAN.MISSING_ROUTE";
    public static final String BUDGET_EXHAUSTED = "CROPS.PLAN.BUDGET_EXHAUSTED";
    public static final String ALREADY_SATISFIED = "CROPS.PLAN.ALREADY_SATISFIED";

    public CropPlanDiagnostic {
        if (code == null || !code.matches("CROPS\\.PLAN\\.[A-Z][A-Z0-9_]{1,40}") || messageKey == null
                || !messageKey.matches("rts\\.crops\\.plan\\.[a-z][A-Za-z0-9._-]{1,80}")
                || detail == null || detail.isBlank() || detail.length() > 200) {
            throw new IllegalArgumentException("invalid crop plan diagnostic");
        }
        Objects.requireNonNull(code, "code");
    }

    public static CropPlanDiagnostic field(String detail) {
        return new CropPlanDiagnostic(FIELD_UNAVAILABLE, "rts.crops.plan.diag.field", detail);
    }

    public static CropPlanDiagnostic parent(String detail) {
        return new CropPlanDiagnostic(MISSING_PARENT, "rts.crops.plan.diag.parent", detail);
    }

    public static CropPlanDiagnostic route(String detail) {
        return new CropPlanDiagnostic(MISSING_ROUTE, "rts.crops.plan.diag.route", detail);
    }

    public static CropPlanDiagnostic budget(String detail) {
        return new CropPlanDiagnostic(BUDGET_EXHAUSTED, "rts.crops.plan.diag.budget", detail);
    }

    public static CropPlanDiagnostic already(String detail) {
        return new CropPlanDiagnostic(ALREADY_SATISFIED, "rts.crops.plan.diag.already", detail);
    }
}
