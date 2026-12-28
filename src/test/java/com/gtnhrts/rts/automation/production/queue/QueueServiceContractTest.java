package com.gtnhrts.rts.automation.production.queue;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.api.data.Codec;
import com.gtnhrts.rts.api.data.DataKey;
import com.gtnhrts.rts.api.data.DataStoreException;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.machine.PortTopology;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.recipe.RecipeCatalog;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.api.resource.ResourceKey;
import com.gtnhrts.rts.api.world.Confidence;
import com.gtnhrts.rts.api.world.Observation;
import com.gtnhrts.rts.autocore.production.queue.QueueEntryStateMachine;
import com.gtnhrts.rts.autocore.production.queue.QueuePersistenceModel;
import com.gtnhrts.rts.core.scope.DataRoot;
import com.gtnhrts.rts.core.store.Backup;
import com.gtnhrts.rts.core.store.DataStore;
import com.gtnhrts.rts.core.store.DataStoreImpl;
import com.gtnhrts.rts.core.store.KindRegistry;
import com.gtnhrts.rts.core.store.NioStoreFileOps;
import com.gtnhrts.rts.core.store.ReadOnlyHandle;
import com.gtnhrts.rts.core.store.RecoveryAction;
import com.gtnhrts.rts.core.store.RecoveryResult;
import com.gtnhrts.rts.core.store.StoreBatch;
import com.gtnhrts.rts.core.store.StoreHandle;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** P065 R2 contract: fake P009/P064/driver + one real P009 QUARANTINE round trip. */
final class QueueServiceContractTest {

    private static final ScopeId SCOPE = ScopeId.solo("p065-contract");
    private static final ItemKey TORCH = ItemKey.of("test:torch", 0, "");
    private static final ItemKey PLATE = ItemKey.of("test:plate", 0, "");

    @Test
    void enqueueMergesAndPersistsBeforeEventsWithMissingScopeReadOnly() {
        Harness h = new Harness();
        ProductionQueue missing = h.adapter.snapshot(SCOPE);
        assertTrue(missing.entries().isEmpty());
        assertFalse(missing.running());
        assertTrue(missing.paused());
        assertEquals(0, missing.revision());
        assertFalse(missing.queueId().isBlank());
        assertEquals(0, h.store.saves);

        QueueEntry first = h.adapter.enqueue(SCOPE, "test:torch", 3, false, Map.of(), false,
                CancelToken.none());
        assertNotNull(first);
        assertEquals("entry-1", first.entryId());
        assertEquals(3, first.count());
        assertEquals(QueueEntryState.QUEUED, first.state());
        assertEquals(1, h.store.saves);
        assertEquals(1, h.adapterRevision());
        assertEquals(List.of(QueueEventPublisher.QUEUE_CHANGED), h.eventTypes());

        QueueEntry merged = h.adapter.enqueue(SCOPE, "test:torch", 2, false, Map.of(), false,
                CancelToken.none());
        assertNotNull(merged);
        assertEquals("entry-1", merged.entryId());
        assertEquals(5, merged.count());
        assertEquals(2, h.store.saves);
        assertEquals(2, h.adapter.snapshot(SCOPE).revision());
        assertEquals(List.of(QueueEventPublisher.QUEUE_CHANGED, QueueEventPublisher.QUEUE_CHANGED),
                h.eventTypes());
        ProductionQueue snapshot = h.adapter.snapshot(SCOPE);
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.entries().clear());
        assertThrows(UnsupportedOperationException.class,
                () -> snapshot.entries().get(0).tags().clear());
    }

    @Test
    void activeLocksAndSaveFailureLeaveMemoryRevisionAndEventsUnchanged() {
        Harness h = new Harness();
        h.adapter.enqueue(SCOPE, "test:torch", 3, false, Map.of(), false, CancelToken.none());
        h.adapter.startEntry(SCOPE, "entry-1");
        assertEquals(QueueEntryState.PLANNING, h.entry("entry-1").state());
        assertTrue(h.callbacks.onOrderOpened(SCOPE, "entry-1", "o-1"));
        assertEquals(2, h.store.saves);
        assertEquals(2, h.adapter.snapshot(SCOPE).revision());
        assertTrue(h.callbacks.onOrderExecuting(SCOPE, "entry-1", "o-1"));
        assertEquals(3, h.store.saves);
        assertEquals(QueueEntryState.EXECUTING, h.entry("entry-1").state());

        assertFalse(h.adapter.setCount(SCOPE, "entry-1", 9));
        assertEquals(3, h.store.saves);
        assertEquals(3, h.adapter.snapshot(SCOPE).revision());
        assertEquals(3, h.entry("entry-1").count());
        assertTrue(h.hasCode("RTS-EXEC-026"));
        assertFalse(h.adapter.removeEntry(SCOPE, "entry-1"));
        assertTrue(h.hasCode("RTS-EXEC-026"));

        QueueEntry queued = h.adapter.enqueue(SCOPE, "test:torch", 2, false, Map.of(), false,
                CancelToken.none());
        assertNotNull(queued);
        assertEquals("entry-2", queued.entryId());
        assertEquals(QueueEntryState.QUEUED, queued.state());
        assertEquals(4, h.store.saves);
        assertEquals(4, h.adapter.snapshot(SCOPE).revision());
        int eventsBefore = h.events.size();
        h.store.failNextSave = true;
        assertFalse(h.adapter.setCount(SCOPE, "entry-2", 9));
        assertEquals(4, h.store.saves);
        assertEquals(4, h.adapter.snapshot(SCOPE).revision());
        assertEquals(2, h.entry("entry-2").count());
        assertEquals(eventsBefore, h.events.size());
        assertTrue(h.hasCode("RTS-EXEC-025"));
        assertTrue(h.sink.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-EXEC-025")
                && "RTS-DATA-004".equals(e.fields().get("dataCode"))));

        h.store.failNextSave = true;
        h.adapter.setRunning(SCOPE, false);
        assertTrue(h.adapter.snapshot(SCOPE).running());
        assertFalse(h.adapter.snapshot(SCOPE).paused());
        assertEquals(4, h.store.saves);
        assertEquals(eventsBefore, h.events.size());
    }

    @Test
    void completionProgressUnderproductionReplayAndPartialCancellation() {
        Harness h = new Harness();
        h.adapter.enqueue(SCOPE, "test:torch", 2, false, Map.of(), false, CancelToken.none());
        h.adapter.enqueue(SCOPE, "test:plate", 1, false, Map.of(), false, CancelToken.none());
        h.adapter.startEntry(SCOPE, "entry-1");
        assertTrue(h.callbacks.onOrderOpened(SCOPE, "entry-1", "o-a"));
        assertTrue(h.callbacks.onOrderExecuting(SCOPE, "entry-1", "o-a"));
        assertFalse(h.callbacks.onOrderCompleted(SCOPE, "entry-1", "o-wrong", 2));
        assertTrue(h.hasCode("RTS-EXEC-030"));
        assertFalse(h.callbacks.onOrderCompleted(SCOPE, "entry-1", "o-a", 1));
        assertTrue(h.hasCode("RTS-EXEC-011"));
        assertEquals(QueueEntryState.EXECUTING, h.entry("entry-1").state());
        assertTrue(h.callbacks.onConfirmedProgress(SCOPE, "entry-1", "o-a", 2));
        int revBefore = (int) h.adapter.snapshot(SCOPE).revision();
        int savesBefore = h.store.saves;
        assertTrue(h.callbacks.onConfirmedProgress(SCOPE, "entry-1", "o-a", 1));
        assertEquals(revBefore, h.adapter.snapshot(SCOPE).revision());
        assertEquals(savesBefore, h.store.saves);

        assertTrue(h.callbacks.onOrderCompleted(SCOPE, "entry-1", "o-a", 2));
        ProductionQueue done = h.adapter.snapshot(SCOPE);
        assertEquals(QueueEntryState.COMPLETED, h.entry("entry-1").state());
        assertEquals(QueueEntryState.PLANNING, h.entry("entry-2").state());
        assertEquals("entry-2", done.selectedEntryId());
        assertEquals(2, h.entry("entry-1").confirmedDone());
        assertEquals(ProductionQueueModelEvents.LAST_PLAN_EVENT, h.eventTypes().get(
                h.eventTypes().size() - 1));
        int afterDoneSaves = h.store.saves;
        assertTrue(h.callbacks.onOrderCompleted(SCOPE, "entry-1", "o-a", 2));
        assertEquals(afterDoneSaves, h.store.saves);
        assertTrue(h.callbacks.onOrderOpened(SCOPE, "entry-2", "o-b"));
        assertTrue(h.callbacks.onOrderExecuting(SCOPE, "entry-2", "o-b"));
        assertTrue(h.callbacks.onOrderCancelled(SCOPE, "entry-2", "o-b", true));
        ProductionQueue cancelled = h.adapter.snapshot(SCOPE);
        assertEquals(QueueEntryState.CANCELLED, h.entry("entry-2").state());
        assertFalse(cancelled.running());
        assertTrue(cancelled.paused());
        assertNull(cancelled.selectedEntryId());
        assertTrue(h.hasCode("RTS-EXEC-027"));
    }

    @Test
    void planningFailureWaitsManualAndCancelTokenOnlySuppressesThisAutoStart() {
        Harness h = new Harness();
        h.adapter.enqueue(SCOPE, "test:torch", 2, false, Map.of(), false, CancelToken.none());
        h.adapter.enqueue(SCOPE, "test:plate", 1, false, Map.of(), false, CancelToken.none());
        h.adapter.startEntry(SCOPE, "entry-1");
        assertTrue(h.callbacks.onOrderOpened(SCOPE, "entry-1", "o-plan"));
        assertTrue(h.callbacks.onOrderWaitingManual(SCOPE, "entry-1", "o-plan", "RTS-PLAN-002"));
        ProductionQueue waiting = h.adapter.snapshot(SCOPE);
        assertEquals(QueueEntryState.WAITING_MANUAL, h.entry("entry-1").state());
        assertEquals("entry-1", waiting.selectedEntryId());
        assertFalse(waiting.running());
        assertTrue(waiting.paused());
        assertEquals(QueueEntryState.QUEUED, h.entry("entry-2").state());
        assertTrue(h.sink.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-PLAN-002")));
        h.adapter.startEntry(SCOPE, "entry-1");
        assertEquals(QueueEntryState.PLANNING, h.entry("entry-1").state());
        assertTrue(h.adapter.snapshot(SCOPE).running());
        assertFalse(h.adapter.snapshot(SCOPE).paused());
        assertEquals(QueueEntryState.QUEUED, h.entry("entry-2").state());

        Harness idle = new Harness();
        idle.adapter.setRunning(SCOPE, true);
        assertTrue(idle.adapter.snapshot(SCOPE).running());
        assertFalse(idle.adapter.snapshot(SCOPE).paused());
        int savesBefore = idle.store.saves;
        CancelToken cancelled = () -> true;
        QueueEntry suppressed = idle.adapter.enqueue(SCOPE, "test:torch", 4, false, Map.of(), false,
                cancelled);
        assertNotNull(suppressed);
        assertEquals(QueueEntryState.QUEUED, suppressed.state());
        assertEquals(savesBefore + 1, idle.store.saves);
        assertEquals(QueueEntryState.QUEUED, idle.entry("entry-1").state());
        assertFalse(idle.eventTypes().contains(QueueEventPublisher.PLAN_START_REQUESTED));
        QueueEntry started = idle.adapter.enqueue(SCOPE, "test:plate", 1, false, Map.of(), false,
                CancelToken.none());
        assertNotNull(started);
        assertEquals(QueueEntryState.QUEUED, started.state());
        assertEquals(QueueEntryState.PLANNING, idle.entry("entry-1").state());
        assertTrue(idle.eventTypes().contains(QueueEventPublisher.PLAN_START_REQUESTED));
    }

    @Test
    void corruptQueueReloadsEmptyPausedAndNextWriteQuarantinesOldBytesThenRecovers() {
        Harness h = new Harness();
        QueueEntry original = h.adapter.enqueue(SCOPE, "test:torch", 2, false, Map.of(), false,
                CancelToken.none());
        assertNotNull(original);
        DataKey key = QueueStore.keyFor(SCOPE);
        QueuePersistenceModel.Stored oldValue = (QueuePersistenceModel.Stored) h.store.values.get(key);
        assertNotNull(oldValue);
        h.store.corrupt = true;
        Harness reloaded = new Harness(h.store);
        ProductionQueue empty = reloaded.adapter.snapshot(SCOPE);
        assertTrue(empty.entries().isEmpty());
        assertFalse(empty.running());
        assertTrue(empty.paused());
        assertEquals(0, empty.revision());
        assertTrue(reloaded.hasCode("RTS-EXEC-025"));
        assertTrue(reloaded.sink.events.stream().anyMatch(e -> e.reasonCode().equals("RTS-EXEC-025")
                && "RTS-DATA-001".equals(e.fields().get("dataCode"))));
        assertEquals(oldValue, h.store.values.get(key));
        QueueEntry recovered = reloaded.adapter.enqueue(SCOPE, "test:torch", 1, false, Map.of(),
                false, CancelToken.none());
        assertNotNull(recovered);
        assertEquals(oldValue, h.store.quarantined.get(key));
        assertNotEquals(oldValue, h.store.values.get(key));
        assertEquals(1, reloaded.adapter.snapshot(SCOPE).entries().size());
        assertTrue(reloaded.adapter.snapshot(SCOPE).paused());
    }

    @Test
    void unsupportedScopeIsRejectedWithoutStoreAccessOrWrites() {
        Harness h = new Harness();
        ScopeId global = ScopeId.global();
        ProductionQueue empty = h.adapter.snapshot(global);
        assertTrue(empty.entries().isEmpty());
        assertTrue(empty.paused());
        assertEquals(0, h.store.handles);
        assertNull(h.adapter.enqueue(global, "test:torch", 1, false, Map.of(), false,
                CancelToken.none()));
        assertFalse(h.adapter.setCount(global, "entry-1", 2));
        assertFalse(h.adapter.removeEntry(global, "entry-1"));
        h.adapter.setRunning(global, true);
        h.adapter.startEntry(global, "entry-1");
        assertEquals(0, h.store.handles);
        assertEquals(0, h.store.saves);
        assertTrue(h.hasCode("RTS-EXEC-030"));
    }

    @Test
    void planningBridgeDeliversReadyAndFailsClosedOnMissingContextOrNonReadyPreview() {
        Harness h = new Harness();
        FakePlanService plans = new FakePlanService();
        RecordingOutcome sink = new RecordingOutcome();
        AtomicInteger providerCalls = new AtomicInteger();
        QueuePlanningBridge bridge = new QueuePlanningBridge((entry, snapshot) -> {
            providerCalls.incrementAndGet();
            return Optional.of(request(entry));
        }, plans, sink);
        h.publisher.addListener(bridge);
        h.adapter.enqueue(SCOPE, "test:torch", 2, false, Map.of(), false, CancelToken.none());
        h.adapter.startEntry(SCOPE, "entry-1");
        assertEquals(1, providerCalls.get());
        assertEquals(List.of("preview", "submit"), plans.calls);
        assertEquals(1, sink.ready.size());
        assertEquals("submit-1", sink.ready.get(0).id().value());
        assertEquals(List.of(), sink.notExecutable);
        // Bridge never mutates/persists queue; P073 still binds order and drives EXECUTING.
        assertEquals(QueueEntryState.PLANNING, h.entry("entry-1").state());
        assertTrue(h.callbacks.onOrderOpened(SCOPE, "entry-1", "o-plan"));
        assertEquals(QueueEntryState.PLANNING, h.entry("entry-1").state());

        Harness missing = new Harness();
        FakePlanService missingPlans = new FakePlanService();
        RecordingOutcome missingSink = new RecordingOutcome();
        QueuePlanningBridge missingBridge = new QueuePlanningBridge((entry, snapshot) ->
                Optional.empty(), missingPlans, missingSink);
        missing.publisher.addListener(missingBridge);
        missing.adapter.enqueue(SCOPE, "test:torch", 1, false, Map.of(), false, CancelToken.none());
        missing.adapter.startEntry(SCOPE, "entry-1");
        assertEquals(0, missingPlans.calls.size());
        assertEquals(List.of("RTS-EXEC-002:plan_request_unavailable"), missingSink.unavailable);
        assertEquals(QueueEntryState.PLANNING, missing.entry("entry-1").state());

        Harness nonReady = new Harness();
        FakePlanService waitingPlans = new FakePlanService();
        waitingPlans.previewStatus = PlanStatus.WAITING_FOR_SELECTION;
        RecordingOutcome waitingSink = new RecordingOutcome();
        QueuePlanningBridge waitingBridge = new QueuePlanningBridge((entry, snapshot) ->
                Optional.of(request(entry)), waitingPlans, waitingSink);
        nonReady.publisher.addListener(waitingBridge);
        nonReady.adapter.enqueue(SCOPE, "test:torch", 1, false, Map.of(), false, CancelToken.none());
        nonReady.adapter.startEntry(SCOPE, "entry-1");
        assertEquals(List.of("preview"), waitingPlans.calls);
        assertEquals(List.of(PlanStatus.WAITING_FOR_SELECTION), waitingSink.notExecutable);
        assertEquals(QueueEntryState.PLANNING, nonReady.entry("entry-1").state());
    }

    @Test
    void realP009StorePreservesCorruptBytesThenAllowsReloadAndCasSave() throws IOException {
        Path temp = Files.createTempDirectory("rts-p065-");
        try {
            Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);
            DataRoot root = DataRoot.of(temp);
            ScopeId scope = ScopeId.solo("p065-real");
            List<DiagnosticEvent> p009Events = new ArrayList<>();
            DiagnosticSink p009Sink = p009Events::add;
            DataStoreImpl store = new DataStoreImpl(root, new KindRegistry(), new NioStoreFileOps(),
                    clock, p009Sink, "p065");
            QueueEventPublisher publisher = new QueueEventPublisher(p009Sink, clock, "p065");
            Harness h = new Harness(new QueueStore(store), publisher);
            QueueEntry saved = h.adapter.enqueue(scope, "test:torch", 2, false, Map.of(), false,
                    CancelToken.none());
            assertNotNull(saved);
            Path queueFile;
            try (Stream<Path> files = Files.walk(root.directory())) {
                queueFile = files.filter(p -> p.toString().endsWith(".rtsd")).findFirst().orElseThrow();
            }
            byte[] corruptBytes = "{\"corrupt\":true,\"bytes\":\"preserve-me\"}"
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(queueFile, corruptBytes);

            List<DiagnosticEvent> reloadEvents = new ArrayList<>();
            DiagnosticSink reloadSink = reloadEvents::add;
            DataStoreImpl store2 = new DataStoreImpl(root, new KindRegistry(), new NioStoreFileOps(),
                    clock, reloadSink, "p065");
            QueueEventPublisher publisher2 = new QueueEventPublisher(reloadSink, clock, "p065");
            QueueScopeRegistry registry2 = new QueueScopeRegistry();
            QueueServiceAdapter reloaded = new QueueServiceAdapter(new QueueStore(store2), registry2,
                    publisher2);
            ProductionQueue empty = reloaded.snapshot(scope);
            assertTrue(empty.entries().isEmpty());
            assertTrue(empty.paused());
            assertFalse(empty.running());
            assertEquals(0, empty.revision());
            assertTrue(reloadEvents.stream().anyMatch(e -> e.reasonCode().equals("RTS-EXEC-025")));
            assertArrayEquals(corruptBytes, Files.readAllBytes(queueFile));

            QueueEntry rebuilt = reloaded.enqueue(scope, "test:torch", 1, false, Map.of(), false,
                    CancelToken.none());
            assertNotNull(rebuilt);
            assertTrue(reloaded.snapshot(scope).paused());
            List<Path> quarantined;
            try (Stream<Path> files = Files.walk(root.directory().resolve("quarantine"))) {
                quarantined = files.filter(Files::isRegularFile).toList();
            }
            assertFalse(quarantined.isEmpty());
            assertTrue(quarantined.stream().anyMatch(p -> {
                try {
                    return Arrays.equals(corruptBytes, Files.readAllBytes(p));
                } catch (IOException failure) {
                    throw new RuntimeException(failure);
                }
            }));
            assertFalse(Arrays.equals(corruptBytes, Files.readAllBytes(queueFile)));

            DataStoreImpl store3 = new DataStoreImpl(root, new KindRegistry(), new NioStoreFileOps(),
                    clock, reloadSink, "p065");
            QueueServiceAdapter afterReload = new QueueServiceAdapter(new QueueStore(store3),
                    new QueueScopeRegistry(), new QueueEventPublisher(reloadSink, clock, "p065"));
            ProductionQueue loaded = afterReload.snapshot(scope);
            assertEquals(1, loaded.entries().size());
            assertTrue(loaded.paused());
            assertTrue(afterReload.setCount(scope, "entry-1", 4));
            assertEquals(4, afterReload.snapshot(scope).entries().get(0).count());
            assertTrue(Files.exists(queueFile));
        } finally {
            try (Stream<Path> files = Files.walk(temp)) {
                for (Path p : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }

    private static PlanRequest request(QueueEntry entry) {
        Observation observation = new Observation(10L, 2L, "test", Confidence.OBSERVED);
        PlanPolicy policy = new PlanPolicy(PlanMode.AUTO, Map.of(), false, true, false,
                List.of(CostTerm.PIN, CostTerm.RECYCLE, CostTerm.TINKERS, CostTerm.MATERIAL,
                        CostTerm.DURATION, CostTerm.MACHINE_TIER, CostTerm.RECIPE_ID), "v1");
        return new PlanRequest(new PlanId("request-" + entry.entryId()), 1L, 2L,
                new Goal(TORCH, entry.count()), Map.of(), observation,
                new RecipeCatalog("test-catalog", 1L, List.of(), List.of()), List.of(),
                new PortTopology("test-topology", 2L, List.of(), Map.of(), List.of(), observation),
                policy, PlanBudget.standard());
    }

    private static Plan plan(PlanRequest request, PlanId id, PlanStatus status) {
        return new Plan(id, request.generation(), request.worldRevision(), status, request.goal(),
                "input", "policy", "plan-" + id.value(), null, List.of(), List.of(), Map.of(),
                List.of(), List.of(), 1L, 1L);
    }

    private static final class ProductionQueueModelEvents {
        static final String LAST_PLAN_EVENT = QueueEventPublisher.PLAN_START_REQUESTED;
    }

    private static final class FakePlanService implements PlanService {
        final List<String> calls = new ArrayList<>();
        PlanStatus previewStatus = PlanStatus.READY;
        PlanStatus submitStatus = PlanStatus.READY;
        boolean throwPreview;

        @Override
        public Plan preview(PlanRequest request) {
            calls.add("preview");
            if (throwPreview) {
                throw new IllegalStateException("preview unavailable");
            }
            return plan(request, new PlanId("preview-1"), previewStatus);
        }

        @Override
        public Plan submit(PlanRequest latestRequest, PlanId previewId) {
            calls.add("submit");
            return plan(latestRequest, new PlanId("submit-1"), submitStatus);
        }

        @Override
        public PlanStatus status(PlanId id) {
            return PlanStatus.READY;
        }

        @Override
        public void cancel(PlanId id) {
        }
    }

    private static final class RecordingOutcome implements QueuePlanningBridge.OutcomeSink {
        final List<Plan> ready = new ArrayList<>();
        final List<PlanStatus> notExecutable = new ArrayList<>();
        final List<String> unavailable = new ArrayList<>();

        @Override
        public void onReady(ScopeId scope, QueueEntry entry, Plan plan) {
            ready.add(plan);
        }

        @Override
        public void onNotExecutable(ScopeId scope, QueueEntry entry, PlanStatus status,
                List<PlanDiagnostic> diagnostics) {
            notExecutable.add(status);
        }

        @Override
        public void onUnavailable(ScopeId scope, QueueEntry entry, String code, String reason) {
            unavailable.add(code + ":" + reason);
        }
    }

    private static final class Harness {
        final FakeDataStore store;
        final RecordingSink sink;
        final QueueEventPublisher publisher;
        final List<QueueEventPublisher.Event> events = new ArrayList<>();
        final QueueServiceAdapter adapter;
        final QueueDriverCallbacks callbacks;

        Harness() {
            this(new FakeDataStore());
        }

        Harness(FakeDataStore sharedStore) {
            this(sharedStore, new RecordingSink());
        }

        private Harness(FakeDataStore sharedStore, RecordingSink recording) {
            this.store = sharedStore;
            this.sink = recording;
            this.publisher = new QueueEventPublisher(recording,
                    Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), "p065");
            this.publisher.addListener(events::add);
            this.adapter = new QueueServiceAdapter(new QueueStore(sharedStore),
                    new QueueScopeRegistry(), publisher);
            this.callbacks = new QueueDriverCallbacks(adapter);
        }

        Harness(QueueStore queueStore, QueueEventPublisher queuePublisher) {
            this.store = null;
            this.sink = new RecordingSink();
            this.publisher = queuePublisher;
            this.publisher.addListener(events::add);
            this.adapter = new QueueServiceAdapter(queueStore, new QueueScopeRegistry(), publisher);
            this.callbacks = new QueueDriverCallbacks(adapter);
        }

        QueueEntry entry(String entryId) {
            return adapter.snapshot(SCOPE).entries().stream()
                    .filter(e -> e.entryId().equals(entryId)).findFirst().orElseThrow();
        }

        long adapterRevision() {
            return adapter.snapshot(SCOPE).revision();
        }

        List<String> eventTypes() {
            return events.stream().map(QueueEventPublisher.Event::type).toList();
        }

        boolean hasCode(String code) {
            return sink.events.stream().anyMatch(e -> e.reasonCode().equals(code));
        }
    }

    private static final class RecordingSink implements DiagnosticSink {
        final List<DiagnosticEvent> events = new ArrayList<>();

        @Override
        public void emit(DiagnosticEvent event) {
            events.add(event);
        }
    }

    private static final class FakeDataStore implements DataStore {
        final Map<DataKey, Object> values = new LinkedHashMap<>();
        final Map<DataKey, String> checksums = new HashMap<>();
        final Map<DataKey, Object> quarantined = new LinkedHashMap<>();
        int saves;
        int handles;
        int sequence;
        boolean corrupt;
        boolean unavailable;
        boolean failNextSave;

        @Override
        public <T> StoreHandle<T> handle(DataKey key, Codec<T> codec) {
            handles++;
            return new StoreHandle<>() {
                @Override
                @SuppressWarnings("unchecked")
                public Optional<T> load() {
                    if (corrupt) {
                        throw new DataStoreException("RTS-DATA-001", "corrupt");
                    }
                    if (unavailable) {
                        throw new DataStoreException("RTS-DATA-004", "io");
                    }
                    return Optional.ofNullable((T) values.get(key));
                }

                @Override
                public String save(T value, String expectedChecksum) {
                    if (failNextSave) {
                        failNextSave = false;
                        throw new DataStoreException("RTS-DATA-004", "io");
                    }
                    String current = checksums.get(key);
                    if (!Objects.equals(expectedChecksum, current)) {
                        throw new DataStoreException("RTS-DATA-005", "conflict");
                    }
                    values.put(key, value);
                    String next = "cs-" + (++sequence);
                    checksums.put(key, next);
                    saves++;
                    return next;
                }

                @Override
                public Optional<String> currentChecksum() {
                    return Optional.ofNullable(checksums.get(key));
                }

                @Override
                public Backup backup(String reason) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void delete(String expectedChecksum) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void close() {
                }
            };
        }

        @Override
        public <T> ReadOnlyHandle<T> importReadOnly(DataKey key, Codec<T> codec) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<DataKey> list(ScopeId scope, int dimension, String kind) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Backup> backups(DataKey key) {
            return List.of();
        }

        @Override
        public RecoveryResult recover(DataKey key, RecoveryAction action, Backup backup) {
            if (action == RecoveryAction.ABANDON_AND_UNBLOCK) {
                if (values.containsKey(key)) {
                    quarantined.put(key, values.remove(key));
                    checksums.remove(key);
                }
                corrupt = false;
                return new RecoveryResult(true, null, "recovered");
            }
            return new RecoveryResult(false, "RTS-DATA-006", "denied");
        }

        @Override
        public StoreBatch batch(ScopeId scope) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void recoverJournal() {
        }
    }
}
