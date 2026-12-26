package com.gtnhrts.rts.automation.plan;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.core.event.DomainEventBus;
import com.gtnhrts.rts.core.event.EventDraft;
import com.gtnhrts.rts.core.event.EventTopics;
import com.gtnhrts.rts.core.event.PublishResult;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Forwards only bounded plan status/diagnostic fields to P026 and P010; never logs arguments or tokens. */
public final class PlanEventPublisher {
    private final DomainEventBus events;
    private final DiagnosticSink diagnostics;

    public PlanEventPublisher(DomainEventBus events, DiagnosticSink diagnostics) {
        this.events = events;
        this.diagnostics = diagnostics;
    }

    /** Returns true only when a configured event bus accepted the draft. Never creates parameters/secrets. */
    public boolean publish(Plan plan, long tick) {
        Objects.requireNonNull(plan, "plan");
        if (tick < 0L) throw new IllegalArgumentException("tick must be >= 0");
        boolean delivered = false;
        if (events != null && !events.isClosed()) {
            try {
                LinkedHashMap<String, String> fields = new LinkedHashMap<>();
                fields.put("planId", plan.id().value());
                fields.put("status", plan.status().name());
                fields.put("generation", Long.toString(plan.generation()));
                fields.put("worldRevision", Long.toString(plan.worldRevision()));
                fields.put("stages", Integer.toString(plan.stages().size()));
                fields.put("shortages", Integer.toString(plan.shortages().size()));
                if (!plan.diagnostics().isEmpty()) fields.put("code", plan.diagnostics().get(0).code());
                long revision = plan.worldRevision() == Long.MAX_VALUE ? Long.MAX_VALUE : plan.worldRevision() + 1L;
                PublishResult result = events.publish(new EventDraft(tick, EventTopics.PLAN, plan.id().value(),
                        revision, fields));
                delivered = result != null && result.delivered();
            } catch (RuntimeException refused) { delivered = false; }
        }
        if (diagnostics != null) {
            for (PlanDiagnostic diagnostic : plan.diagnostics()) {
                try {
                    Map<String, String> fields = Map.of("planId", plan.id().value(), "status", plan.status().name(),
                            "code", diagnostic.code());
                    diagnostics.emit(new DiagnosticEvent(0L, 0L, "automation.plan", diagnostic.code(),
                            mapSeverity(diagnostic.severity()), plan.id().value(), plan.id().value(), fields,
                            null, null));
                } catch (RuntimeException isolated) { /* publisher never fails a plan result */ }
            }
        }
        return delivered;
    }

    private static Severity mapSeverity(com.gtnhrts.rts.api.plan.PlanSeverity severity) {
        return switch (severity) {
            case INFO -> Severity.INFO;
            case WARN -> Severity.WARN;
            case ERROR -> Severity.ERROR;
        };
    }
}
