package com.gtnhrts.rts.autocore.plan.budget;

import com.gtnhrts.rts.api.plan.PlanStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Submission decision: only READY is executable; 006 means changed but executable, 018 stale. */
public record SubmitVerdict(boolean executable, boolean changedRouteOrQuantity, PlanStatus status, String code,
        List<String> reasons) {

    public SubmitVerdict {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(reasons, "reasons");
        if (status != PlanStatus.READY && status != PlanStatus.STALE) {
            throw new IllegalArgumentException("submit verdict status must be READY or STALE");
        }
        if (executable != (status == PlanStatus.READY)) {
            throw new IllegalArgumentException("only READY is executable");
        }
        if (!(code.isEmpty() || BudgetCodes.PLAN_RECOMPUTED_CHANGED.equals(code)
                || BudgetCodes.PLAN_STALE.equals(code))) {
            throw new IllegalArgumentException("unsupported submit verdict code");
        }
        if (!executable && !BudgetCodes.PLAN_STALE.equals(code)) {
            throw new IllegalArgumentException("non-executable verdict must be RTS-PLAN-018");
        }
        if (executable && BudgetCodes.PLAN_STALE.equals(code)) {
            throw new IllegalArgumentException("executable verdict cannot be stale");
        }
        if (changedRouteOrQuantity && !BudgetCodes.PLAN_RECOMPUTED_CHANGED.equals(code)) {
            throw new IllegalArgumentException("changed route/quantity must carry RTS-PLAN-006");
        }
        List<String> copy = new ArrayList<>();
        for (String reason : reasons) {
            String value = Objects.requireNonNull(reason, "reason");
            if (value.isEmpty()) {
                throw new IllegalArgumentException("reason token must not be empty");
            }
            copy.add(value);
        }
        reasons = List.copyOf(copy);
    }

    public static SubmitVerdict ready(boolean changed, List<String> reasons) {
        return new SubmitVerdict(true, changed, PlanStatus.READY,
                changed ? BudgetCodes.PLAN_RECOMPUTED_CHANGED : "", reasons);
    }

    public static SubmitVerdict stale(List<String> reasons) {
        return new SubmitVerdict(false, false, PlanStatus.STALE, BudgetCodes.PLAN_STALE, reasons);
    }
}
