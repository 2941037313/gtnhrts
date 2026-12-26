package com.gtnhrts.rts.automation.plan;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.recipe.RecipeId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDiagnostics;
import com.gtnhrts.rts.autocore.plan.core.PlanCoreDraft;
import com.gtnhrts.rts.autocore.plan.core.SearchOutcome;
import com.gtnhrts.rts.autocore.plan.service.PlanRevisionGuard;
import com.gtnhrts.rts.autocore.plan.service.PlanServiceEngine;
import com.gtnhrts.rts.core.event.InMemoryEventBus;
import com.gtnhrts.rts.core.runtime.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** P064 R2/headless adapter contract: fake snapshot source, fake clock, injected pure planner. */
final class PlanServiceContractTest {
    private static final ItemKey ORE = ItemKey.of("test:ore", 0, "");
    private static final ItemKey INGOT = ItemKey.of("test:ingot", 0, "");
    private static final Goal GOAL = new Goal(INGOT, 1);
    private static final long GENERATION = 1L, REVISION = 2L;

    private static final class StepClock implements Clock {
        long nanos;
        @Override public long epochMillis() { return 1000L + nanos / 1_000_000L; }
        @Override public long monotonicNanos() { return nanos; }
    }

    private static PlanPolicy policy(PlanMode mode, Map<ResourceKey, RecipeId> pins) {
        return new PlanPolicy(mode, pins, false, true, false,
                List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL,
                        CostTerm.DURATION, CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), "v1");
    }

    private static Observation observation(long revision) {
        return new Observation(10L, revision, "test-source", Confidence.OBSERVED);
    }

    private static PlanSnapshotSource.Snapshot snapshot(boolean confirmedStockKnown, Map<ResourceKey, Integer> stock,
            PlanPolicy policy) {
        Observation obs = observation(REVISION);
        return new PlanSnapshotSource.Snapshot(GENERATION, REVISION, obs, confirmedStockKnown, stock,
                new RecipeCatalog("test-catalog", 1L, List.of(), List.of()), List.of(),
                new PortTopology("test-topology", REVISION, List.of(), Map.of(), List.of(), obs), policy,
                PlanBudget.standard());
    }

    private static PlanCoreDraft readyDraft(PlanStage stage, List<PlanDiagnostic> diagnostics) {
        return new PlanCoreDraft(SearchOutcome.READY, stage == null ? List.of() : List.of(stage), List.of(),
                stage == null ? Map.of() : Map.of(ORE, stage.batches()), List.of(), diagnostics, 3L, 5L);
    }

    private static PlanStage stage(String path, int batches) {
        return new PlanStage(0, path + "-0", new RecipeId(path), batches, Map.of(ORE, batches), Map.of(INGOT, batches),
                Map.of(), List.of(), 0, Optional.empty(), Set.of(), Set.of());
    }

    private static PlanServiceEngine engine(PlanServiceEngine.CorePlanner planner) {
        return new PlanServiceEngine(PlanRevisionGuard.fixed(GENERATION, REVISION), new StepClock(), planner);
    }

    private static PlanSnapshotSource source(AtomicReference<Optional<PlanSnapshotSource.Snapshot>> value) {
        return value::get;
    }

    private static final class CapturingSink implements DiagnosticSink {
        final List<DiagnosticEvent> events = new ArrayList<>();
        boolean fail;
        @Override public void emit(DiagnosticEvent event) {
            if (fail) throw new IllegalStateException("fixture-sink-unavailable");
            events.add(event);
        }
    }

    @Test
    void previewLatestAssemblesFreshRequestFromSnapshotAndPublishesBoundedEventAndDiagnostic() {
        AtomicReference<Optional<PlanSnapshotSource.Snapshot>> source =
                new AtomicReference<>(Optional.of(snapshot(true, Map.of(ORE, 2), policy(PlanMode.AUTO, Map.of()))));
        List<PlanRequest> seen = new ArrayList<>();
        PlanDiagnostic warning = PlanCoreDiagnostics.diagnostic(PlanCoreDiagnostics.CHANCED_TARGET, PlanSeverity.WARN,
                "chance", "plan", Map.of("chanceBp", 5000));
        PlanServiceEngine engine = engine((request, hooks) -> {
            seen.add(request);
            return readyDraft(stage("test:press", 1), List.of(warning));
        });
        InMemoryEventBus bus = new InMemoryEventBus();
        CapturingSink sink = new CapturingSink();
        PlanEventPublisher publisher = new PlanEventPublisher(bus, sink);
        PlanServiceAdapter adapter = new PlanServiceAdapter(engine, source(source), new PlanRequestFactory(), publisher);
        Optional<Plan> maybe = adapter.previewLatest(GOAL);
        assertTrue(maybe.isPresent());
        Plan plan = maybe.orElseThrow();
        assertEquals(PlanStatus.READY, plan.status());
        assertEquals(1, plan.stages().size());
        assertTrue(plan.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-013")));
        assertEquals(1L, bus.lastSeq());
        assertEquals(1, sink.events.size());
        DiagnosticEvent event = sink.events.get(0);
        assertEquals("RTS-PLAN-013", event.reasonCode());
        assertEquals(Severity.WARN, event.severity());
        assertEquals(plan.id().value(), event.operationId());
        assertEquals(Map.of("planId", plan.id().value(), "status", "READY", "code", "RTS-PLAN-013"), event.fields());
        assertEquals(1, seen.size());
        PlanRequest request = seen.get(0);
        assertTrue(request.requestId().value().startsWith("request-"));
        assertEquals(GENERATION, request.generation());
        assertEquals(REVISION, request.worldRevision());
        assertEquals(GOAL, request.goal());
        assertEquals(Map.of(ORE, 2), request.confirmedStock());
        assertEquals(Confidence.OBSERVED, request.observation().confidence());
        assertEquals(REVISION, request.observation().worldRevision());
        assertTrue(request.stations().isEmpty());
        assertEquals(REVISION, request.topology().observation().worldRevision());
        assertTrue(request.catalog().recipes().isEmpty());
        assertEquals(engine, engine);
        assertEquals(PlanStatus.READY, adapter.status(plan.id()));
    }

    @Test
    void unknownOrUnavailableSnapshotNeverGuessesStockAndLeavesExistingPlansUntouched() {
        AtomicReference<Optional<PlanSnapshotSource.Snapshot>> source =
                new AtomicReference<>(Optional.of(snapshot(false, Map.of(ORE, 99), policy(PlanMode.AUTO, Map.of()))));
        AtomicInteger calls = new AtomicInteger();
        // Use the real solver directly for clear fail-closed status while checking the assembled request.
        AtomicReference<PlanRequest> assembled = new AtomicReference<>();
        PlanServiceEngine realEngine = new PlanServiceEngine(PlanRevisionGuard.fixed(GENERATION, REVISION), new StepClock(),
                (request, hooks) -> {
                    calls.incrementAndGet();
                    assembled.set(request);
                    return new com.gtnhrts.rts.autocore.plan.core.PlanCoreSolver().solve(request, hooks);
                });
        PlanServiceAdapter adapter = new PlanServiceAdapter(realEngine, source(source), new PlanRequestFactory(),
                new PlanEventPublisher(new InMemoryEventBus(), new CapturingSink()));
        Plan unsupported = adapter.previewLatest(GOAL).orElseThrow();
        assertEquals(PlanStatus.UNSUPPORTED, unsupported.status());
        assertTrue(unsupported.stages().isEmpty());
        assertTrue(unsupported.shortages().isEmpty());
        assertTrue(unsupported.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-001")));
        assertFalse(unsupported.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-007")));
        assertEquals(1, calls.get());
        assertTrue(assembled.get().confirmedStock().isEmpty());
        assertEquals(Confidence.UNKNOWN, assembled.get().observation().confidence());

        source.set(Optional.empty());
        int before = calls.get();
        assertTrue(adapter.previewLatest(GOAL).isEmpty());
        assertEquals(before, calls.get());
        assertThrows(IllegalStateException.class, () -> adapter.latestRequest(GOAL));
        source.set(Optional.of(snapshot(true, Map.of(INGOT, 1), policy(PlanMode.AUTO, Map.of()))));
        Plan readyFromConfirmedStock = adapter.previewLatest(GOAL).orElseThrow();
        assertEquals(PlanStatus.READY, readyFromConfirmedStock.status());
        assertTrue(readyFromConfirmedStock.stages().isEmpty(), "goal already in confirmed stock needs no stage");
        assertEquals(Map.of(INGOT, 1), assembled.get().confirmedStock());
        assertEquals(before + 1, calls.get());
    }

    @Test
    void submitStatusCancelDelegateThroughAdapterAndPublishOnlyResults() {
        AtomicReference<Optional<PlanSnapshotSource.Snapshot>> source =
                new AtomicReference<>(Optional.of(snapshot(true, Map.of(ORE, 2), policy(PlanMode.AUTO, Map.of()))));
        AtomicInteger calls = new AtomicInteger();
        PlanServiceEngine engine = engine((request, hooks) -> {
            int call = calls.incrementAndGet();
            return readyDraft(stage(call == 1 ? "test:press" : "test:hammer", 1), List.of());
        });
        InMemoryEventBus bus = new InMemoryEventBus();
        CapturingSink sink = new CapturingSink();
        PlanServiceAdapter adapter = new PlanServiceAdapter(engine, source(source), new PlanRequestFactory(),
                new PlanEventPublisher(bus, sink));
        Plan preview = adapter.previewLatest(GOAL).orElseThrow();
        PlanRequest latest = adapter.latestRequest(GOAL);
        Plan submitted = adapter.submit(latest, preview.id());
        assertEquals(PlanStatus.READY, submitted.status(), "diagnostics=" + submitted.diagnostics());
        assertEquals(preview.id(), submitted.previewOf());
        assertTrue(submitted.diagnostics().stream().anyMatch(d -> d.code().equals("RTS-PLAN-006")));
        assertEquals(2L, bus.lastSeq());
        assertEquals(PlanStatus.READY, adapter.status(submitted.id()));
        adapter.cancel(submitted.id());
        assertEquals(PlanStatus.CANCELLED, adapter.status(submitted.id()));
        assertEquals(2L, bus.lastSeq(), "cancel does not fabricate another published plan event");
        adapter.cancel(submitted.id());
        adapter.cancel(new PlanId("unknown-id"));
        assertEquals(PlanStatus.STALE, adapter.status(new PlanId("unknown-id")));
        assertEquals(2, calls.get());
        assertTrue(sink.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-PLAN-006")));
    }

    @Test
    void registrationPublishesOneServiceOnceAndIsRetryableAfterRegistrarFailure() {
        List<PlanService> registered = new ArrayList<>();
        PlanServiceAdapter adapter = new PlanServiceAdapter(
                engine((request, hooks) -> readyDraft(null, List.of())), () -> Optional.empty(),
                new PlanRequestFactory(), null);
        PlanServiceRegistration registration = new PlanServiceRegistration(adapter);
        assertSame(adapter, registration.service());
        assertFalse(registration.registered());
        assertThrows(RuntimeException.class, () -> registration.register(service -> { throw new IllegalStateException("down"); }));
        assertFalse(registration.registered());
        assertTrue(registration.register(registered::add));
        assertTrue(registration.registered());
        assertFalse(registration.register(registered::add));
        assertEquals(List.of(adapter), registered);
        assertSame(adapter, registered.get(0));
        assertThrows(NullPointerException.class, () -> registration.register(null));
        assertThrows(NullPointerException.class, () -> new PlanServiceRegistration(null));
    }

    @Test
    void publisherFailsOpenForClosedBusAndFailingSinkWithoutThrowingOrLeaking() {
        InMemoryEventBus bus = new InMemoryEventBus();
        bus.close();
        CapturingSink failing = new CapturingSink();
        failing.fail = true;
        Plan plan = engine((request, hooks) -> readyDraft(stage("test:press", 1), List.of())).preview(
                new PlanRequest(new PlanId("direct"), GENERATION, REVISION, GOAL, Map.of(), observation(REVISION),
                        new RecipeCatalog("cat", 1L, List.of(), List.of()), List.of(),
                        new PortTopology("topo", REVISION, List.of(), Map.of(), List.of(), observation(REVISION)),
                        policy(PlanMode.AUTO, Map.of()), PlanBudget.standard()));
        PlanEventPublisher publisher = new PlanEventPublisher(bus, failing);
        assertFalse(publisher.publish(plan, 5L));
        assertThrows(IllegalArgumentException.class, () -> publisher.publish(plan, -1L));
        assertThrows(IllegalArgumentException.class, () -> new PlanSnapshotSource.Snapshot(GENERATION, REVISION,
                observation(REVISION + 1L), true, Map.of(), new RecipeCatalog("cat", 1L, List.of(), List.of()),
                List.of(), new PortTopology("topo", REVISION, List.of(), Map.of(), List.of(), observation(REVISION)),
                policy(PlanMode.AUTO, Map.of()), PlanBudget.standard()));
    }
}
