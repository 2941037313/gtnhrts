package com.gtnhrts.rts.autocore.plan.budget;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanPolicy;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.autocore.plan.cost.PlanHashes;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.Generation;
import java.util.Objects;

/**
 * One planning attempt bound to an immutable request, budget/clock/cancel token and live
 * generation. It never allocates a PlanId, creates reservations, executes actions or reuses the
 * attempt after abort. finalStatus implements CANCELLED > STALE > UNSUPPORTED > BUDGET > proposed.
 */
public final class PlanAttempt {

    private final PlanRequest request;
    private final PlanBudget budget;
    private final Clock clock;
    private final CancelToken cancelToken;
    private final PlanBudgetGuard guard;
    private final String policyHash;
    private final String inputHash;
    private boolean stale;
    private String staleReason = "";
    private PlanStatus unsupportedStatus;
    private String unsupportedCode = "";

    private PlanAttempt(PlanRequest request, PlanBudget budget, Clock clock, CancelToken cancelToken,
            PlanBudgetGuard guard, String policyHash) {
        this.request = request;
        this.budget = budget;
        this.clock = clock;
        this.cancelToken = cancelToken;
        this.guard = guard;
        this.policyHash = policyHash;
        this.inputHash = PlanHashes.inputHash(request);
    }

    public static PlanAttempt start(PlanRequest request, PlanBudget budget, Clock clock, CancelToken cancelToken,
            long liveGeneration, long liveWorldRevision) {
        if (request == null || budget == null || clock == null || cancelToken == null
                || liveGeneration < 0 || liveWorldRevision < 0) {
            throw new IllegalArgumentException("request, budget, clock, cancelToken and live values are required");
        }
        PlanBudgetGuard guard = PlanBudgetGuard.start(budget, clock, cancelToken);
        String hash = PlanHashes.policyHash(request.policy(), budget);
        PlanAttempt attempt = new PlanAttempt(request, budget, clock, cancelToken, guard, hash);
        if (request.generation() != liveGeneration) {
            attempt.markStale("generationMismatch");
        } else if (request.worldRevision() != liveWorldRevision) {
            attempt.markStale("worldRevisionMismatch");
        } else if (request.observation().confidence() != Confidence.CONFIRMED
                && request.observation().confidence() != Confidence.OBSERVED) {
            attempt.unsupportedStatus = PlanStatus.UNSUPPORTED;
            attempt.unsupportedCode = BudgetCodes.PLAN_INPUT_UNKNOWN;
        } else if (hasCatalogError(request)) {
            attempt.unsupportedStatus = PlanStatus.UNSUPPORTED;
            attempt.unsupportedCode = BudgetCodes.PLAN_UNSUPPORTED;
        }
        return attempt;
    }

    private static boolean hasCatalogError(PlanRequest request) {
        for (PlanDiagnostic diagnostic : request.catalog().diagnostics()) {
            if (diagnostic.severity() == PlanSeverity.ERROR) {
                return true;
            }
        }
        return false;
    }

    public PlanBudgetGuard guard() {
        return guard;
    }

    public Generation generation() {
        return Generation.of(request.generation());
    }

    public long worldRevision() {
        return request.worldRevision();
    }

    /** Expected policy fingerprint derived from the attempt's policy and budget. */
    public String policyHash() {
        return policyHash;
    }

    /** P061 canonical input fingerprint bound to this immutable request. */
    public String inputHash() {
        return inputHash;
    }

    public PlanStatus abortStatus() {
        if (cancelToken.isCancelled() || guard.outcome() == BudgetOutcome.CANCELLED) {
            return PlanStatus.CANCELLED;
        }
        if (stale) {
            return PlanStatus.STALE;
        }
        if (unsupportedStatus != null) {
            return unsupportedStatus;
        }
        if (guard.outcome() != BudgetOutcome.CONTINUE) {
            return PlanStatus.BUDGET_EXHAUSTED;
        }
        return null;
    }

    public String abortCode() {
        PlanStatus status = abortStatus();
        if (status == null) {
            return "";
        }
        return switch (status) {
            case CANCELLED -> BudgetCodes.PLAN_CANCELLED;
            case STALE -> BudgetCodes.PLAN_STALE;
            case UNSUPPORTED -> unsupportedCode.isEmpty() ? BudgetCodes.PLAN_UNSUPPORTED : unsupportedCode;
            case BUDGET_EXHAUSTED -> BudgetCodes.PLAN_BUDGET_EXHAUSTED;
            default -> "";
        };
    }

    /** Revalidates live generation, world revision and policy fingerprint during search. */
    public GenerationVerdict checkLive(Generation current, long liveWorldRevision, String livePolicyHash) {
        return checkLive(current, liveWorldRevision, inputHash, livePolicyHash);
    }

    /** Revalidates P061 input/policy fingerprints as well as generation and world revision. */
    public GenerationVerdict checkLive(Generation current, long liveWorldRevision, String liveInputHash,
            String livePolicyHash) {
        if (current == null || liveInputHash == null || livePolicyHash == null) {
            throw new IllegalArgumentException("current generation, liveInputHash and livePolicyHash are required");
        }
        String reason = "";
        if (!current.matches(generation())) {
            reason = "generationMismatch";
        } else if (liveWorldRevision != request.worldRevision()) {
            reason = "worldRevisionMismatch";
        } else if (!inputHash.equals(liveInputHash)) {
            reason = "inputHashMismatch";
        } else if (!policyHash.equals(livePolicyHash)) {
            reason = "policyHashMismatch";
        }
        if (!reason.isEmpty()) {
            markStale(reason);
            return GenerationVerdict.stale(BudgetCodes.PLAN_STALE, staleReason);
        }
        if (stale) {
            return GenerationVerdict.stale(BudgetCodes.PLAN_STALE, staleReason);
        }
        return GenerationVerdict.live();
    }

    /**
     * Maps the planner's proposed status through attempt aborts. Cancellation wins, then stale,
     * unsupported, budget exhaustion, and only then the proposed READY/NO_SOLUTION/WAITING status.
     */
    public PlanStatus finalStatus(PlanStatus proposed) {
        Objects.requireNonNull(proposed, "proposed");
        if (cancelToken.isCancelled() || guard.outcome() == BudgetOutcome.CANCELLED) {
            return PlanStatus.CANCELLED;
        }
        if (stale) {
            return PlanStatus.STALE;
        }
        if (unsupportedStatus != null) {
            return unsupportedStatus;
        }
        if (guard.outcome() != BudgetOutcome.CONTINUE) {
            return PlanStatus.BUDGET_EXHAUSTED;
        }
        return proposed;
    }

    public BudgetSnapshot snapshot() {
        return guard.snapshot();
    }

    private void markStale(String reason) {
        if (!stale) {
            stale = true;
            staleReason = reason;
        }
    }

    /** P061 is the single hash authority; this helper only delegates and retains no second encoding. */
    public static String policyHash(PlanPolicy policy, PlanBudget budget) {
        if (policy == null || budget == null) {
            throw new IllegalArgumentException("policy and budget are required");
        }
        return PlanHashes.policyHash(policy, budget);
    }
}
