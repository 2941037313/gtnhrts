package com.gtnhrts.rts.automation.plan;

import com.gtnhrts.rts.api.plan.Goal;
import com.gtnhrts.rts.api.plan.Plan;
import com.gtnhrts.rts.api.plan.PlanId;
import com.gtnhrts.rts.api.plan.PlanRequest;
import com.gtnhrts.rts.api.plan.PlanService;
import com.gtnhrts.rts.api.plan.PlanStatus;
import com.gtnhrts.rts.autocore.plan.service.PlanServiceEngine;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** Thin PlanService adapter over the pure engine; it only reads the injected snapshot seam for requests. */
public final class PlanServiceAdapter implements PlanService {
    private final PlanServiceEngine engine;
    private final PlanSnapshotSource source;
    private final PlanRequestFactory factory;
    private final PlanEventPublisher publisher;
    private final String instanceTag = UUID.randomUUID().toString();
    private final AtomicLong requestSequence = new AtomicLong();

    public PlanServiceAdapter(PlanServiceEngine engine, PlanSnapshotSource source, PlanRequestFactory factory,
            PlanEventPublisher publisher) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.source = Objects.requireNonNull(source, "source");
        this.factory = Objects.requireNonNull(factory, "factory");
        this.publisher = publisher;
    }

    /** Current snapshot to request assembly; unavailable source stays unknown/UNSUPPORTED, never default stock. */
    public PlanRequest latestRequest(Goal goal) {
        Objects.requireNonNull(goal, "goal");
        PlanId requestId = new PlanId("request-" + instanceTag + "-" + requestSequence.incrementAndGet());
        PlanSnapshotSource.Snapshot snapshot;
        try { snapshot = source.read(goal).orElse(null); }
        catch (RuntimeException unavailable) { snapshot = null; }
        if (snapshot == null) throw new IllegalStateException("plan snapshot unavailable");
        return factory.create(requestId, goal, snapshot);
    }

    /** Explicit convenience entry: assembles a fresh request from the injected source then previews it. */
    public Optional<Plan> previewLatest(Goal goal) {
        PlanRequest request;
        try { request = latestRequest(goal); }
        catch (RuntimeException unavailable) { return Optional.empty(); }
        Plan plan = preview(request);
        return Optional.of(plan);
    }

    @Override public Plan preview(PlanRequest request) {
        Plan plan = engine.preview(request);
        if (publisher != null) publisher.publish(plan, 0L);
        return plan;
    }

    @Override public Plan submit(PlanRequest latestRequest, PlanId previewId) {
        Plan plan = engine.submit(latestRequest, previewId);
        if (publisher != null) publisher.publish(plan, 0L);
        return plan;
    }

    @Override public PlanStatus status(PlanId id) { return engine.status(id); }
    @Override public void cancel(PlanId id) { engine.cancel(id); }
}
