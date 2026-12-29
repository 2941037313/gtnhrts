package com.gtnhrts.rts.automation.step1.plan;

import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanService;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDiagnostics;
import com.gtnhrts.rts.autocore.plan.service.PlanHashCanonicalizer;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Register-once {@link PlanService} facade that resolves the current world-scoped
 * {@link RecipePlanSession} at call time. W7 registers this once in {@code AutomationModule.onLoad}
 * (replacing the bare engine) and rebinds the session supplier when entering/leaving a world.
 *
 * <p>Without an active session, preview/submit fail closed with a STALE plan carrying RTS-PLAN-018,
 * status is STALE and cancel is a no-op; no stale plan from a previous world can be executed.
 */
public final class RecipePlanService implements PlanService {

    private final Supplier<RecipePlanSession> sessions;
    private final String instanceTag = UUID.randomUUID().toString();
    private final AtomicLong sequence = new AtomicLong();

    public RecipePlanService(Supplier<RecipePlanSession> sessions) {
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    @Override public Plan preview(PlanRequest request) {
        Objects.requireNonNull(request, "request");
        RecipePlanSession session = current();
        if (session == null) {
            return unavailable(request, null, PlanStatus.STALE, PlanCoreDiagnostics.STALE_PLAN);
        }
        return session.planService().preview(request);
    }

    @Override public Plan submit(PlanRequest latestRequest, PlanId previewId) {
        Objects.requireNonNull(latestRequest, "latestRequest");
        RecipePlanSession session = current();
        if (session == null) {
            return unavailable(latestRequest, previewId, PlanStatus.STALE, PlanCoreDiagnostics.STALE_PLAN);
        }
        return session.planService().submit(latestRequest, previewId);
    }

    @Override public PlanStatus status(PlanId id) {
        RecipePlanSession session = current();
        return session == null ? PlanStatus.STALE : session.planService().status(id);
    }

    @Override public void cancel(PlanId id) {
        RecipePlanSession session = current();
        if (session != null) session.planService().cancel(id);
    }

    private RecipePlanSession current() {
        try {
            RecipePlanSession session = sessions.get();
            return session == null || session.closed() ? null : session;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private Plan unavailable(PlanRequest request, PlanId previewOf, PlanStatus status, String code) {
        PlanId id = new PlanId("plan-unavailable-" + instanceTag + "-" + sequence.incrementAndGet());
        String inputHash = PlanHashCanonicalizer.inputHash(request);
        String policyHash = PlanHashCanonicalizer.policyHash(request.policy(), request.budget());
        Plan draft = new Plan(id, request.generation(), request.worldRevision(), status, request.goal(),
                inputHash, policyHash, "", previewOf, List.of(), List.of(), java.util.Map.of(),
                List.of(), List.of(new com.gtnhrts.rts.api.plan.PlanDiagnostic(code,
                com.gtnhrts.rts.api.plan.PlanSeverity.ERROR, RecipePlanCodes.MSG_NO_SESSION,
                java.util.Map.of(), -1, "plan")), 0L, 0L);
        String hash = PlanHashCanonicalizer.planHash(draft);
        return new Plan(draft.id(), draft.generation(), draft.worldRevision(), draft.status(), draft.goal(),
                draft.inputHash(), draft.policyHash(), hash, draft.previewOf(), draft.stages(), draft.edges(),
                draft.baseResourcesUsed(), draft.shortages(), draft.diagnostics(), draft.nodesVisited(),
                draft.elapsedMillis());
    }
}
