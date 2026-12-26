package com.gtnhrts.rts.autocore.plan.service;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanBudget;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanService;
import com.gtnhrts.rts.api.plan.PlanStage;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.plan.ShortageProof;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.autocore.plan.budget.BudgetSnapshot;
import com.gtnhrts.rts.autocore.plan.budget.BudgetCodes;
import com.gtnhrts.rts.autocore.plan.budget.PlanAttempt;
import com.gtnhrts.rts.autocore.plan.budget.SubmitRecomputer;
import com.gtnhrts.rts.autocore.plan.budget.SubmitVerdict;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDraft;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreHooks;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreSolver;
import com.gtnhrts.rts.autocore.plan.core.SearchOutcome;
import com.gtnhrts.rts.autocore.plan.diag.DiagnosticText;
import com.gtnhrts.rts.autocore.plan.diag.ShortageProofBuilder;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.Generation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * P0 PlanService orchestrator. It owns only in-memory sessions, delegates search/budget/proofs/
 * hashes to P057/P061/P062/P063 and never creates reservations, receipts, orders or world writes.
 */
public final class PlanServiceEngine implements PlanService {
    @FunctionalInterface
    public interface CorePlanner {
        PlanCoreDraft solve(PlanRequest request, PlanCoreHooks hooks);
    }

    private final PlanSessionStore sessions = new PlanSessionStore();
    private final PlanRevisionGuard revisionGuard;
    private final Clock clock;
    private final CorePlanner planner;
    private final String instanceTag = UUID.randomUUID().toString();
    private final AtomicLong sequence = new AtomicLong();

    public PlanServiceEngine(PlanRevisionGuard revisionGuard, Clock clock) {
        this(revisionGuard, clock, (request, hooks) -> new PlanCoreSolver().solve(request, hooks));
    }

    public PlanServiceEngine(PlanRevisionGuard revisionGuard, Clock clock, CorePlanner planner) {
        this.revisionGuard = Objects.requireNonNull(revisionGuard, "revisionGuard");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.planner = Objects.requireNonNull(planner, "planner");
    }

    /** Test/diagnostics read-only facade; session methods enforce their own synchronization. */
    public PlanSessionStore sessions() { return sessions; }

    private PlanId nextId() {
        return new PlanId("plan-" + instanceTag + "-" + sequence.incrementAndGet());
    }

    @Override public Plan preview(PlanRequest request) {
        Objects.requireNonNull(request, "request");
        PlanId id = nextId();
        PlanSession session = sessions.create(id, request, null);
        PlanValidation.Result requestCheck = PlanValidation.validateRequest(request);
        if (!requestCheck.valid()) {
            Plan invalid = failurePlan(id, request, null, PlanStatus.UNSUPPORTED, DiagnosticText.STOCK_UNKNOWN);
            session.complete(invalid);
            return invalid;
        }
        synchronized (session) {
            if (!session.beginPlanning()) {
                Plan cancelled = failurePlan(id, request, null, PlanStatus.CANCELLED, DiagnosticText.CANCELLED);
                session.markCancelled(cancelled);
                return cancelled;
            }
        }
        Plan plan = solveAttempt(id, request, null, session);
        synchronized (session) {
            if (session.isCancelled()) {
                Plan cancelled = plan.status() == PlanStatus.CANCELLED ? plan
                        : invalidatedPlan(plan, PlanStatus.CANCELLED, DiagnosticText.CANCELLED);
                session.markCancelled(cancelled);
                return cancelled;
            }
            if (plan.status() == PlanStatus.READY && !liveMatches(plan.generation(), plan.worldRevision())) {
                plan = invalidatedPlan(plan, PlanStatus.STALE, DiagnosticText.STALE);
            }
            session.complete(plan);
            return plan;
        }
    }

    @Override public Plan submit(PlanRequest latestRequest, PlanId previewId) {
        Objects.requireNonNull(latestRequest, "latestRequest");
        PlanId newId = nextId();
        if (previewId == null)
            return failureResult(newId, latestRequest, previewId, PlanStatus.STALE, DiagnosticText.STALE);
        PlanSession preview = sessions.find(previewId).orElse(null);
        if (preview == null)
            return failureResult(newId, latestRequest, previewId, PlanStatus.STALE, DiagnosticText.STALE);
        Plan previewPlan;
        synchronized (preview) {
            if (preview.state() == PlanSession.State.READY
                    && !liveMatches(preview.generation(), preview.worldRevision())) {
                preview.markConsumed();
                preview.markStale(invalidatedPlan(preview.plan(), PlanStatus.STALE, DiagnosticText.STALE));
                return failureResult(newId, latestRequest, previewId, PlanStatus.STALE, DiagnosticText.STALE);
            }
            if (preview.consumed() || preview.state() == PlanSession.State.REQUESTED
                    || preview.state() == PlanSession.State.PLANNING || preview.state() == PlanSession.State.CANCELLED
                    || preview.state() == PlanSession.State.STALE) {
                return failureResult(newId, latestRequest, previewId, PlanStatus.STALE, DiagnosticText.STALE);
            }
            if (latestRequest.generation() < preview.generation()
                    || latestRequest.worldRevision() < preview.worldRevision()) {
                preview.markConsumed();
                preview.markStale(invalidatedPlan(preview.plan(), PlanStatus.STALE, DiagnosticText.STALE));
                return failureResult(newId, latestRequest, previewId, PlanStatus.STALE, DiagnosticText.STALE);
            }
            if (!PlanValidation.validateRequest(latestRequest).valid()) {
                preview.markConsumed();
                preview.markStale(invalidatedPlan(preview.plan(), PlanStatus.STALE, DiagnosticText.STALE));
                return failureResult(newId, latestRequest, previewId, PlanStatus.UNSUPPORTED, DiagnosticText.STOCK_UNKNOWN);
            }
            if (!confirmedObservation(latestRequest)) {
                preview.markConsumed();
                preview.markStale(invalidatedPlan(preview.plan(), PlanStatus.STALE, DiagnosticText.STALE));
                return failureResult(newId, latestRequest, previewId, PlanStatus.UNSUPPORTED, DiagnosticText.STOCK_UNKNOWN);
            }
            previewPlan = preview.plan();
            if (previewPlan == null || !preview.markConsumed())
                return failureResult(newId, latestRequest, previewId, PlanStatus.STALE, DiagnosticText.STALE);
        }
        PlanSession fresh = sessions.create(newId, latestRequest, previewId);
        synchronized (fresh) {
            if (!fresh.beginPlanning()) {
                Plan cancelled = failurePlan(newId, latestRequest, previewId, PlanStatus.CANCELLED,
                        DiagnosticText.CANCELLED);
                fresh.markCancelled(cancelled);
                synchronized (preview) {
                    if (preview.state() != PlanSession.State.CANCELLED && preview.state() != PlanSession.State.STALE)
                        preview.markStale(invalidatedPlan(previewPlan, PlanStatus.STALE, DiagnosticText.STALE));
                }
                return cancelled;
            }
        }
        CancelToken cancel = () -> preview.isCancelled() || fresh.isCancelled();
        Plan recomputed = solveAttempt(newId, latestRequest, previewId, cancel);
        synchronized (preview) {
            if (preview.isCancelled() || fresh.isCancelled()) {
                if (preview.state() != PlanSession.State.STALE && !preview.isCancelled())
                    preview.markStale(invalidatedPlan(previewPlan, PlanStatus.STALE, DiagnosticText.STALE));
                Plan cancelled = invalidatedPlan(recomputed, PlanStatus.CANCELLED, DiagnosticText.CANCELLED);
                synchronized (fresh) { fresh.markCancelled(cancelled); }
                return cancelled;
            }
            if (preview.state() != PlanSession.State.CANCELLED && preview.state() != PlanSession.State.STALE)
                preview.markStale(invalidatedPlan(previewPlan, PlanStatus.STALE, DiagnosticText.STALE));
            Plan result;
            if (recomputed.status() == PlanStatus.CANCELLED) {
                result = invalidatedPlan(recomputed, PlanStatus.CANCELLED, DiagnosticText.CANCELLED);
            } else {
                PlanRevisionGuard.Revision liveNow = liveRevision();
                if (liveNow == null) {
                    result = invalidatedPlan(recomputed, PlanStatus.STALE, DiagnosticText.STALE);
                } else {
                    SubmitVerdict verdict;
                    try {
                        verdict = SubmitRecomputer.evaluate(comparisonPreview(previewPlan, latestRequest), recomputed, latestRequest,
                                liveNow.generation(), liveNow.worldRevision(),
                                PlanHashCanonicalizer.policyHash(latestRequest.policy(), latestRequest.budget()));
                    } catch (RuntimeException failClosed) {
                        verdict = SubmitVerdict.stale(List.of("submitEvaluationFailed"));
                    }
                    if (verdict.executable()) {
                        Plan candidate = recomputed;
                        PlanDiff diff = PlanDiff.compare(previewPlan, recomputed);
                        if (verdict.changedRouteOrQuantity() || diff.changed()) {
                            String changed = diff.changed() ? diff.changedArgument() : "route|quantity";
                            candidate = addDiagnostic(recomputed, rootDiagnostic(BudgetCodes.PLAN_RECOMPUTED_CHANGED,
                                    Map.of("changed", changed)));
                        }
                        if (!PlanValidation.validate(latestRequest, candidate).valid())
                            result = invalidatedPlan(recomputed, PlanStatus.STALE, DiagnosticText.STALE);
                        else result = candidate;
                    } else {
                        result = invalidatedPlan(recomputed, PlanStatus.STALE, DiagnosticText.STALE);
                    }
                }
            }
            synchronized (fresh) {
                if (fresh.isCancelled()) {
                    Plan cancelled = invalidatedPlan(result, PlanStatus.CANCELLED, DiagnosticText.CANCELLED);
                    fresh.markCancelled(cancelled);
                    return cancelled;
                }
                fresh.complete(result);
            }
            return result;
        }
    }

    private Plan failureResult(PlanId id, PlanRequest request, PlanId previewOf, PlanStatus status, String code) {
        Plan failed = failurePlan(id, request, previewOf, status, code);
        PlanSession session = sessions.find(id).orElse(null);
        if (session == null) session = sessions.create(id, request, previewOf);
        session.complete(failed);
        return failed;
    }

    @Override public PlanStatus status(PlanId id) {
        PlanSession session = sessions.find(id).orElse(null);
        if (session == null) return PlanStatus.STALE;
        synchronized (session) {
            if (session.state() == PlanSession.State.READY
                    && !liveMatches(session.generation(), session.worldRevision()))
                session.markStale(invalidatedPlan(session.plan(), PlanStatus.STALE, DiagnosticText.STALE));
            if (session.state() == PlanSession.State.READY && session.plan() != null) return PlanStatus.READY;
            if (session.state() == PlanSession.State.STALE) return PlanStatus.STALE;
            if (session.state() == PlanSession.State.CANCELLED) return PlanStatus.CANCELLED;
            return session.state().planStatus();
        }
    }

    @Override public void cancel(PlanId id) {
        PlanSession session = sessions.find(id).orElse(null);
        if (session == null) return;
        synchronized (session) {
            if (!session.requestCancel()) return;
            if (session.state() == PlanSession.State.READY || session.state() == PlanSession.State.WAITING_FOR_SELECTION) {
                session.markCancelled(invalidatedPlan(session.plan(), PlanStatus.CANCELLED, DiagnosticText.CANCELLED));
            } else {
                session.markCancelled(null);
            }
        }
    }

    private Plan solveAttempt(PlanId id, PlanRequest request, PlanId previewOf, CancelToken cancelToken) {
        try {
            PlanRevisionGuard.Revision live = revisionGuard.current();
            if (live == null) return failurePlan(id, request, previewOf, PlanStatus.STALE, DiagnosticText.STALE);
            PlanAttempt attempt = PlanAttempt.start(request, request.budget(), clock, cancelToken,
                    live.generation(), live.worldRevision());
            PlanCoreHooks hooks = new PlanCoreHooks() {
                @Override public com.gtnhrts.rts.autocore.plan.core.SearchGuard guard() {
                    return attempt.guard().asSearchGuard();
                }
            };
            PlanCoreDraft draft = planner.solve(request, hooks);
            if (draft == null) return failurePlan(id, request, previewOf, PlanStatus.BUDGET_EXHAUSTED,
                    DiagnosticText.BUDGET_EXHAUSTED);
            PlanRevisionGuard.Revision after = revisionGuard.current();
            if (after != null) attempt.checkLive(Generation.of(after.generation()), after.worldRevision(),
                    PlanHashCanonicalizer.inputHash(request),
                    PlanHashCanonicalizer.policyHash(request.policy(), request.budget()));
            BudgetSnapshot budget = attempt.snapshot();
            ShortageProofBuilder.Result proof = ShortageProofBuilder.build(new ShortageProofBuilder.Input(
                    draft, request.goal().key(), budget, null));
            PlanStatus proposed = proposedStatus(draft, proof);
            PlanStatus status = attempt.finalStatus(proposed);
            if (status == PlanStatus.READY && proposed != PlanStatus.READY) status = PlanStatus.BUDGET_EXHAUSTED;
            if (status == PlanStatus.NO_SOLUTION && (proposed != PlanStatus.NO_SOLUTION || !proof.complete()
                    || !proof.hasShortages())) status = PlanStatus.BUDGET_EXHAUSTED;
            if ((status == PlanStatus.READY || status == PlanStatus.NO_SOLUTION)
                    && !withinBudget(request.budget(), draft)) status = PlanStatus.BUDGET_EXHAUSTED;
            List<PlanDiagnostic> diagnostics = new ArrayList<>(proof.diagnostics());
            addStatusDiagnostic(diagnostics, status);
            boolean executable = status == PlanStatus.READY;
            boolean shortages = status == PlanStatus.NO_SOLUTION;
            boolean evidenceOnly = executable || shortages;
            Plan plan = assemble(id, request, previewOf, status,
                    executable ? draft.stages() : List.of(), executable ? draft.edges() : List.of(),
                    executable ? draft.baseResourcesUsed() : Map.of(), shortages ? proof.shortages() : List.of(),
                    diagnostics, evidenceOnly ? draft.nodesVisited() : 0L, evidenceOnly ? draft.elapsedMillis() : 0L);
            if (!PlanValidation.validate(request, plan).valid()) {
                if (cancelToken.isCancelled())
                    return failurePlan(id, request, previewOf, PlanStatus.CANCELLED, DiagnosticText.CANCELLED);
                return failurePlan(id, request, previewOf, PlanStatus.BUDGET_EXHAUSTED, DiagnosticText.BUDGET_EXHAUSTED);
            }
            return plan;
        } catch (RuntimeException failure) {
            if (cancelToken.isCancelled())
                return failurePlan(id, request, previewOf, PlanStatus.CANCELLED, DiagnosticText.CANCELLED);
            return failurePlan(id, request, previewOf, PlanStatus.BUDGET_EXHAUSTED, DiagnosticText.BUDGET_EXHAUSTED);
        }
    }

    private static boolean withinBudget(PlanBudget budget, PlanCoreDraft draft) {
        return draft.elapsedMillis() <= budget.maxMillis() && draft.nodesVisited() <= budget.maxNodes()
                && draft.stages().size() <= budget.maxStages();
    }

    private static boolean confirmedObservation(PlanRequest request) {
        Confidence confidence = request.observation().confidence();
        return confidence == Confidence.CONFIRMED || confidence == Confidence.OBSERVED;
    }

    private static PlanStatus proposedStatus(PlanCoreDraft draft, ShortageProofBuilder.Result proof) {
        return switch (draft.outcome()) {
            case READY -> PlanStatus.READY;
            case EXHAUSTED -> proof.complete() && proof.hasShortages() ? PlanStatus.NO_SOLUTION
                    : PlanStatus.BUDGET_EXHAUSTED;
            case BUDGET, TRUNCATED -> PlanStatus.BUDGET_EXHAUSTED;
            case CANCELLED -> PlanStatus.CANCELLED;
            case UNSUPPORTED -> PlanStatus.UNSUPPORTED;
            case WAITING_FOR_SELECTION -> PlanStatus.WAITING_FOR_SELECTION;
        };
    }

    private static void addStatusDiagnostic(List<PlanDiagnostic> diagnostics, PlanStatus status) {
        String code = switch (status) {
            case STALE -> DiagnosticText.STALE;
            case CANCELLED -> DiagnosticText.CANCELLED;
            case BUDGET_EXHAUSTED -> DiagnosticText.BUDGET_EXHAUSTED;
            case UNSUPPORTED -> diagnostics.stream().anyMatch(d -> d.code().equals(DiagnosticText.STOCK_UNKNOWN)
                    || d.code().equals(DiagnosticText.UNSUPPORTED)) ? "" : DiagnosticText.UNSUPPORTED;
            default -> "";
        };
        if (code.isEmpty() || diagnostics.stream().anyMatch(d -> d.code().equals(code))) return;
        diagnostics.add(rootDiagnostic(code, Map.of()));
    }

    private static PlanDiagnostic rootDiagnostic(String code, Map<String, Object> args) {
        return new PlanDiagnostic(code, DiagnosticText.severity(code), DiagnosticText.diagKey(code), args, -1, "plan");
    }

    private static Plan addDiagnostic(Plan plan, PlanDiagnostic diagnostic) {
        if (plan.diagnostics().stream().anyMatch(d -> d.code().equals(diagnostic.code()))) return plan;
        List<PlanDiagnostic> diagnostics = new ArrayList<>(plan.diagnostics());
        diagnostics.add(diagnostic);
        Plan draft = new Plan(plan.id(), plan.generation(), plan.worldRevision(), plan.status(), plan.goal(),
                plan.inputHash(), plan.policyHash(), "", plan.previewOf(), plan.stages(), plan.edges(),
                plan.baseResourcesUsed(), plan.shortages(), diagnostics, plan.nodesVisited(), plan.elapsedMillis());
        return withHash(draft);
    }

    private static Plan invalidatedPlan(Plan plan, PlanStatus status, String code) {
        List<PlanDiagnostic> diagnostics = new ArrayList<>();
        if (plan != null) for (PlanDiagnostic diagnostic : plan.diagnostics())
            if (!diagnostic.code().equals(DiagnosticText.CHANGED_ROUTE_OR_QUANTITY)) diagnostics.add(diagnostic);
        if (diagnostics.stream().noneMatch(d -> d.code().equals(code))) diagnostics.add(rootDiagnostic(code, Map.of()));
        Plan draft = new Plan(plan.id(), plan.generation(), plan.worldRevision(), status, plan.goal(),
                plan.inputHash(), plan.policyHash(), "", plan.previewOf(), List.of(), List.of(), Map.of(), List.of(),
                diagnostics, 0L, 0L);
        return withHash(draft);
    }

    private static Plan failurePlan(PlanId id, PlanRequest request, PlanId previewOf, PlanStatus status, String code) {
        Goal goal = Objects.requireNonNull(request.goal(), "goal");
        String inputHash = PlanHashCanonicalizer.inputHash(request);
        String policyHash = PlanHashCanonicalizer.policyHash(request.policy(), request.budget());
        List<PlanDiagnostic> diagnostics = List.of(rootDiagnostic(code, Map.of()));
        Plan draft = new Plan(id, request.generation(), request.worldRevision(), status, goal, inputHash, policyHash,
                "", previewOf, List.of(), List.of(), Map.of(), List.of(), diagnostics, 0L, 0L);
        return withHash(draft);
    }

    private static Plan assemble(PlanId id, PlanRequest request, PlanId previewOf, PlanStatus status,
            List<PlanStage> stages, List<com.gtnhrts.rts.api.plan.PlanEdge> edges, Map<ResourceKey, Integer> base,
            List<ShortageProof> shortages, List<PlanDiagnostic> diagnostics, long nodes, long elapsed) {
        Plan draft = new Plan(id, request.generation(), request.worldRevision(), status, request.goal(),
                PlanHashCanonicalizer.inputHash(request), PlanHashCanonicalizer.policyHash(request.policy(), request.budget()),
                "", previewOf, stages, edges, base, shortages, diagnostics, nodes, elapsed);
        return withHash(draft);
    }

    private static Plan withHash(Plan draft) {
        String hash = PlanHashCanonicalizer.planHash(draft);
        return new Plan(draft.id(), draft.generation(), draft.worldRevision(), draft.status(), draft.goal(),
                draft.inputHash(), draft.policyHash(), hash, draft.previewOf(), draft.stages(), draft.edges(),
                draft.baseResourcesUsed(), draft.shortages(), draft.diagnostics(), draft.nodesVisited(), draft.elapsedMillis());
    }

    /**
     * P062 SubmitRecomputer assumes preview and latest share the same input/policy fingerprint.
     * P064/C04 submit intentionally accepts a NEWER latest snapshot and re-plans it. This
     * internal bridge carries only the preview's old route/quantity values under latest's
     * hashes so P062 remains the sole verdict/diff authority; it is never returned, stored or
     * exposed, and the original preview is still what gets consumed/compared for diagnostics.
     */
    private static Plan comparisonPreview(Plan preview, PlanRequest latest) {
        Plan draft = new Plan(preview.id(), preview.generation(), preview.worldRevision(), preview.status(),
                preview.goal(), PlanHashCanonicalizer.inputHash(latest),
                PlanHashCanonicalizer.policyHash(latest.policy(), latest.budget()), "", preview.previewOf(),
                preview.stages(), preview.edges(), preview.baseResourcesUsed(), preview.shortages(),
                preview.diagnostics(), 0L, 0L);
        return withHash(draft);
    }

    private boolean liveMatches(long generation, long worldRevision) {
        PlanRevisionGuard.Revision live = liveRevision();
        return live != null && live.generation() == generation && live.worldRevision() == worldRevision;
    }

    private PlanRevisionGuard.Revision liveRevision() {
        try { return revisionGuard.current(); }
        catch (RuntimeException unavailable) { return null; }
    }
}
