package com.gtnhrts.rts.automation.production.queue;

import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanService;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.api.plan.ProductionQueue;
import com.gtnhrts.rts.api.plan.QueueEntry;
import com.gtnhrts.rts.autocore.production.queue.ProductionQueueModel;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Explicit bridge from a persisted PLAN_START_REQUESTED event to P064. It never invents a
 * PlanRequest, never caches a Plan and never mutates the queue itself.
 */
public final class QueuePlanningBridge implements QueueEventPublisher.Listener {

    @FunctionalInterface
    public interface PlanRequestProvider {
        Optional<PlanRequest> latest(QueueEntry entry, ProductionQueue snapshot);
    }

    public interface OutcomeSink {
        void onReady(ScopeId scope, QueueEntry entry, Plan plan);

        void onNotExecutable(ScopeId scope, QueueEntry entry, PlanStatus status,
                List<PlanDiagnostic> diagnostics);

        void onUnavailable(ScopeId scope, QueueEntry entry, String code, String reason);
    }

    public enum Outcome { READY, NOT_EXECUTABLE, NO_CONTEXT, SERVICE_FAILED }

    public record Attempt(Outcome outcome, Plan plan, String code, String reason) {
        public Attempt {
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    public static final String INCOMPLETE = "RTS-EXEC-002";
    public static final String ILLEGAL = "RTS-EXEC-030";

    private final PlanRequestProvider provider;
    private final PlanService planService;
    private final OutcomeSink sink;

    public QueuePlanningBridge(PlanRequestProvider provider, PlanService planService,
            OutcomeSink sink) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.planService = Objects.requireNonNull(planService, "planService");
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    @Override
    public void onQueueEvent(QueueEventPublisher.Event event) {
        if (event != null && QueueEventPublisher.PLAN_START_REQUESTED.equals(event.type())) {
            QueueEntry entry = ProductionQueueModel.entry(event.queue(), event.entryId());
            if (entry != null) {
                process(event.scope(), entry, event.queue());
            }
        }
    }

    public Attempt process(ScopeId scope, QueueEntry entry, ProductionQueue snapshot) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(entry, "entry");
        Objects.requireNonNull(snapshot, "snapshot");
        if (entry.state() != com.gtnhrts.rts.api.plan.QueueEntryState.PLANNING
                || !entry.entryId().equals(snapshot.selectedEntryId())) {
            return unavailable(scope, entry, ILLEGAL, "entry_not_planning");
        }
        Optional<PlanRequest> request;
        try {
            request = provider.latest(entry, snapshot);
            if (request == null) {
                request = Optional.empty();
            }
        } catch (RuntimeException missing) {
            return unavailable(scope, entry, INCOMPLETE, "plan_request_unavailable");
        }
        if (request.isEmpty()) {
            return unavailable(scope, entry, INCOMPLETE, "plan_request_unavailable");
        }
        PlanRequest latest = request.get();
        Plan preview;
        try {
            preview = planService.preview(latest);
        } catch (RuntimeException failed) {
            return unavailable(scope, entry, ILLEGAL, "plan_service_failed");
        }
        if (preview == null) {
            return unavailable(scope, entry, ILLEGAL, "plan_service_returned_null");
        }
        if (preview.status() != PlanStatus.READY) {
            sink.onNotExecutable(scope, entry, preview.status(), preview.diagnostics());
            return new Attempt(Outcome.NOT_EXECUTABLE, preview, null, preview.status().name());
        }
        Plan submitted;
        try {
            submitted = planService.submit(latest, preview.id());
        } catch (RuntimeException failed) {
            return unavailable(scope, entry, ILLEGAL, "plan_submit_failed");
        }
        if (submitted == null) {
            return unavailable(scope, entry, ILLEGAL, "plan_service_returned_null");
        }
        if (submitted.status() != PlanStatus.READY) {
            sink.onNotExecutable(scope, entry, submitted.status(), submitted.diagnostics());
            return new Attempt(Outcome.NOT_EXECUTABLE, submitted, null,
                    submitted.status().name());
        }
        sink.onReady(scope, entry, submitted);
        return new Attempt(Outcome.READY, submitted, null, "READY");
    }

    private Attempt unavailable(ScopeId scope, QueueEntry entry, String code, String reason) {
        sink.onUnavailable(scope, entry, code, reason);
        return new Attempt(Outcome.NO_CONTEXT, null, code, reason);
    }
}
