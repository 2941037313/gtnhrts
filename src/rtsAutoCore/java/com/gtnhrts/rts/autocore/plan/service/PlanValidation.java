package com.gtnhrts.rts.autocore.plan.service;

import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.autocore.plan.diag.DiagnosticText;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** P064-only consistency checks; C04 api records and P061/P063 remain untouched. */
public final class PlanValidation {
    public record Result(boolean valid, List<String> errors) {
        public Result {
            errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
            if (valid && !errors.isEmpty()) throw new IllegalArgumentException("valid result has errors");
        }
    }

    private PlanValidation() { }

    public static Result validateRequest(PlanRequest request) {
        if (request == null) return new Result(false, List.of("request.null"));
        List<String> errors = new ArrayList<>();
        if (request.observation().worldRevision() != request.worldRevision()) errors.add("observation.worldRevision");
        if (request.catalog().catalogId().isEmpty()) errors.add("catalog.id");
        if (request.policy().tieBreakVersion().isEmpty()) errors.add("policy.tieBreak");
        return new Result(errors.isEmpty(), errors);
    }

    public static Result validate(PlanRequest request, Plan plan) {
        List<String> errors = new ArrayList<>();
        if (request == null || plan == null) return new Result(false, List.of("null.input"));
        if (plan.generation() != request.generation()) errors.add("generation");
        if (plan.worldRevision() != request.worldRevision()) errors.add("worldRevision");
        if (!plan.goal().equals(request.goal())) errors.add("goal");
        try {
            if (!plan.inputHash().equals(PlanHashCanonicalizer.inputHash(request))) errors.add("inputHash");
            if (!plan.policyHash().equals(PlanHashCanonicalizer.policyHash(request.policy(), request.budget()))) errors.add("policyHash");
            if (!plan.planHash().equals(PlanHashCanonicalizer.planHash(plan))) errors.add("planHash");
        } catch (RuntimeException invalid) { errors.add("hash.notCanonical"); }
        if (plan.elapsedMillis() > request.budget().maxMillis()) errors.add("elapsed.budget");
        if (plan.nodesVisited() > request.budget().maxNodes()) errors.add("nodes.budget");
        if (plan.status() == PlanStatus.READY) {
            if (!plan.shortages().isEmpty()) errors.add("READY.shortages");
            if (plan.stages().size() > request.budget().maxStages()) errors.add("READY.stageBudget");
            for (int i = 0; i < plan.stages().size(); i++) {
                PlanStage stage = plan.stages().get(i);
                if (stage.index() != i) { errors.add("stage.index"); break; }
            }
        } else if (plan.status() == PlanStatus.NO_SOLUTION) {
            if (plan.stages().isEmpty() == false || !plan.edges().isEmpty() || !plan.baseResourcesUsed().isEmpty())
                errors.add("NO_SOLUTION.planFields");
            if (plan.shortages().isEmpty()) errors.add("NO_SOLUTION.noProof");
        } else {
            if (!plan.stages().isEmpty() || !plan.edges().isEmpty() || !plan.baseResourcesUsed().isEmpty()
                    || !plan.shortages().isEmpty()) errors.add("nonExecutable.planFields");
        }
        if (plan.status() == PlanStatus.STALE && !plan.shortages().isEmpty()) errors.add("STALE.shortages");
        for (var diagnostic : plan.diagnostics()) if (!DiagnosticText.isKnown(diagnostic.code())) {
            errors.add("diagnostic.code"); break;
        }
        return new Result(errors.isEmpty(), errors);
    }

    public static void requireValid(PlanRequest request, Plan plan) {
        Result result = validate(request, plan);
        if (!result.valid()) throw new IllegalArgumentException("invalid plan: " + String.join(",", result.errors()));
    }
}
