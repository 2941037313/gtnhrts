package com.gtnhrts.rts.test.core.async;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.async.AsyncCodes;
import com.gtnhrts.rts.core.async.AsyncContext;
import com.gtnhrts.rts.core.async.AsyncHandle;
import com.gtnhrts.rts.core.async.AsyncRequest;
import com.gtnhrts.rts.core.async.AsyncResult;
import com.gtnhrts.rts.core.async.AsyncState;
import com.gtnhrts.rts.core.async.Apply;
import com.gtnhrts.rts.core.async.Compute;
import com.gtnhrts.rts.core.async.DefaultAsyncTaskService;
import com.gtnhrts.rts.core.event.DomainEvent;
import com.gtnhrts.rts.core.event.DomainEventBus;
import com.gtnhrts.rts.core.event.EventSubscriber;
import com.gtnhrts.rts.core.event.EventTopics;
import com.gtnhrts.rts.core.event.InMemoryEventBus;
import com.gtnhrts.rts.core.event.PublishResult;
import com.gtnhrts.rts.core.event.SubscriptionId;
import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.Executor;
import com.gtnhrts.rts.core.runtime.Generation;
import com.gtnhrts.rts.core.runtime.GenerationSource;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.MainThreadViolation;
import com.gtnhrts.rts.core.runtime.RuntimeCodes;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class BackgroundTasksTest {

    @Test
    void asyncCodesAndStateSetsAreFrozen() {
        assertEquals("RTS-ASYNC-001", AsyncCodes.QUEUE_FULL);
        assertEquals("RTS-ASYNC-002", AsyncCodes.CANCELLED);
        assertEquals("RTS-ASYNC-003", AsyncCodes.APPLY_FAILED);
        assertEquals("RTS-ASYNC-004", AsyncCodes.SUPERSEDED);
        assertEquals(List.of("QUEUED", "RUNNING", "APPLYING", "APPLIED", "DISCARDED",
                        "FAILED", "CANCELLED", "REJECTED"),
                Arrays.stream(AsyncState.values()).map(Enum::name).toList());
        for (AsyncState state : AsyncState.values()) {
            boolean active = state == AsyncState.QUEUED || state == AsyncState.RUNNING
                    || state == AsyncState.APPLYING;
            boolean terminal = state == AsyncState.APPLIED || state == AsyncState.DISCARDED
                    || state == AsyncState.FAILED || state == AsyncState.CANCELLED
                    || state == AsyncState.REJECTED;
            assertEquals(active, state.isActive(), state.name());
            assertEquals(terminal, state.isTerminal(), state.name());
        }
    }

    @Test
    void requestAndResultValueObjectsValidateBoundaryContracts() {
        Generation generation = Generation.initial();
        Budget budget = Budget.unlimited();
        Compute<Integer> compute = context -> 1;
        Apply<Integer> apply = result -> { };
        String maxKey = "a".repeat(96);
        String maxLabel = "a".repeat(32);
        AsyncRequest<Integer> valid = new AsyncRequest<>(
                maxKey, generation, 0L, 0L, budget, maxLabel, compute, apply);
        assertEquals(maxKey, valid.operationKey());
        assertEquals(maxLabel, valid.label());

        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "", generation, 0L, 0L, budget, "job", compute, apply));
        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "a".repeat(97), generation, 0L, 0L, budget, "job", compute, apply));
        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "bad/key", generation, 0L, 0L, budget, "job", compute, apply));
        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "bad key", generation, 0L, 0L, budget, "job", compute, apply));
        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "job", generation, -1L, 0L, budget, "job", compute, apply));
        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "job", generation, 0L, -1L, budget, "job", compute, apply));
        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "job", generation, 0L, 0L, budget, "", compute, apply));
        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "job", generation, 0L, 0L, budget, "a".repeat(33), compute, apply));
        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "job", generation, 0L, 0L, budget, "Upper", compute, apply));
        assertThrows(IllegalArgumentException.class, () -> new AsyncRequest<>(
                "job", generation, 0L, 0L, budget, "-bad", compute, apply));
        assertThrows(NullPointerException.class, () -> new AsyncRequest<>(
                null, generation, 0L, 0L, budget, "job", compute, apply));
        assertThrows(NullPointerException.class, () -> new AsyncRequest<>(
                "job", null, 0L, 0L, budget, "job", compute, apply));
        assertThrows(NullPointerException.class, () -> new AsyncRequest<>(
                "job", generation, 0L, 0L, null, "job", compute, apply));
        assertThrows(NullPointerException.class, () -> new AsyncRequest<>(
                "job", generation, 0L, 0L, budget, null, compute, apply));
        assertThrows(NullPointerException.class, () -> new AsyncRequest<>(
                "job", generation, 0L, 0L, budget, "job", null, apply));
        assertThrows(NullPointerException.class, () -> new AsyncRequest<>(
                "job", generation, 0L, 0L, budget, "job", compute, null));

        AsyncResult<Integer> result = new AsyncResult<>(
                "async-1", "job", 5, generation, 0L, 0L, 0L, 0L);
        assertEquals(5, result.value());
        assertThrows(NullPointerException.class, () -> new AsyncResult<>(
                "async-1", "job", null, generation, 0L, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new AsyncResult<>(
                "", "job", 5, generation, 0L, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new AsyncResult<>(
                "async-1", "", 5, generation, 0L, 0L, 0L, 0L));
        assertThrows(NullPointerException.class, () -> new AsyncResult<>(
                "async-1", "job", 5, null, 0L, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new AsyncResult<>(
                "async-1", "job", 5, generation, -1L, 0L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new AsyncResult<>(
                "async-1", "job", 5, generation, 0L, -1L, 0L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new AsyncResult<>(
                "async-1", "job", 5, generation, 0L, 0L, -1L, 0L));
        assertThrows(IllegalArgumentException.class, () -> new AsyncResult<>(
                "async-1", "job", 5, generation, 0L, 0L, 0L, -1L));
    }

    @Test
    void successfulTaskRunsInWorkerAndAppliesOnceOnMainThread() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(7L);
        f.revision.set(3L);
        f.ticker.set(10L);
        f.clock.advanceMillis(2L);
        AtomicInteger computed = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        AtomicReference<AsyncResult<String>> delivered = new AtomicReference<>();
        AtomicReference<Boolean> computeOnMain = new AtomicReference<>();
        AtomicReference<Boolean> applyOnMain = new AtomicReference<>();
        AtomicReference<AsyncContext> seenContext = new AtomicReference<>();
        Budget budget = Budget.ofUnits(100L);
        AsyncRequest<String> request = new AsyncRequest<>(
                "plan:job-1", Generation.initial(), 7L, 3L, budget, "plan-core",
                context -> {
                    computed.incrementAndGet();
                    computeOnMain.set(f.main.isMainThread());
                    seenContext.set(context);
                    return "result-42";
                },
                result -> {
                    applied.incrementAndGet();
                    applyOnMain.set(f.main.isMainThread());
                    delivered.set(result);
                });

        AsyncHandle handle = f.service.submit(request);
        assertEquals("async-1", handle.operationId());
        assertEquals("plan:job-1", handle.operationKey());
        assertEquals(AsyncState.QUEUED, handle.state());
        assertEquals("", handle.code());
        assertFalse(handle.isDone());
        assertEquals(1, f.service.activeCount());
        assertFalse(f.service.isIdle());
        assertEquals(1, f.executor.pending());
        assertEquals(List.of("plan-core"), f.executor.labels);
        assertEquals(0, computed.get());
        assertEquals(0, applied.get());

        f.runWorker();
        assertEquals(1, computed.get());
        assertEquals(0, applied.get());
        assertEquals(AsyncState.RUNNING, handle.state());
        assertEquals("", handle.code());
        assertEquals(1, f.main.pending());
        AsyncContext context = seenContext.get();
        assertEquals("plan:job-1", context.operationKey());
        assertEquals(Generation.initial(), context.generation());
        assertEquals(7L, context.worldRevision());
        assertEquals(3L, context.revision());
        assertEquals(10L, context.submittedTick());
        assertSame(budget, context.budget());
        assertSame(context.cancelToken(), context.cancelToken());
        assertFalse(context.cancelToken().isCancelled());
        assertEquals(Boolean.FALSE, computeOnMain.get());
        assertTrue(f.log.events.isEmpty());

        f.ticker.set(12L);
        f.clock.advanceMillis(5L);
        f.main.drain();
        assertEquals(1, applied.get());
        assertEquals(Boolean.TRUE, applyOnMain.get());
        assertEquals(AsyncState.APPLIED, handle.state());
        assertEquals("", handle.code());
        assertTrue(handle.isDone());
        assertTrue(f.service.isIdle());
        assertEquals(0, f.service.activeCount());

        AsyncResult<String> result = delivered.get();
        assertEquals("async-1", result.operationId());
        assertEquals("plan:job-1", result.operationKey());
        assertEquals("result-42", result.value());
        assertEquals(Generation.initial(), result.generation());
        assertEquals(7L, result.worldRevision());
        assertEquals(3L, result.revision());
        assertEquals(10L, result.submittedTick());
        assertEquals(12L, result.completedTick());

        assertEquals(1, f.log.events.size());
        DomainEvent event = f.log.events.get(0);
        assertEquals(12L, event.tick());
        assertEquals(EventTopics.ASYNC, event.topic());
        assertEquals("async-1", event.aggregateId());
        assertEquals(1L, event.revision());
        assertEquals(Set.of("operationKey", "state", "code", "label", "submittedTick",
                        "completedTick", "elapsedMs"),
                event.fields().keySet());
        assertEquals("plan:job-1", event.fields().get("operationKey"));
        assertEquals("APPLIED", event.fields().get("state"));
        assertEquals("", event.fields().get("code"));
        assertEquals("plan-core", event.fields().get("label"));
        assertEquals("10", event.fields().get("submittedTick"));
        assertEquals("12", event.fields().get("completedTick"));
        assertEquals("5", event.fields().get("elapsedMs"));
    }

    @Test
    void computeFailureAndNullResultAreIsolatedAndDoNotApply() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(1L);
        f.revision.set(1L);
        AtomicInteger applyCount = new AtomicInteger();
        AsyncHandle thrown = f.service.submit(new AsyncRequest<>(
                "job:throw", Generation.initial(), 1L, 1L, Budget.unlimited(), "job",
                context -> {
                    throw new IllegalStateException("compute failed");
                },
                result -> applyCount.incrementAndGet()));
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.FAILED, thrown.state());
        assertEquals(RuntimeCodes.BACKGROUND_FAILURE, thrown.code());
        assertTrue(thrown.isDone());

        AsyncHandle nullReturn = f.service.submit(new AsyncRequest<>(
                "job:null", Generation.initial(), 1L, 1L, Budget.unlimited(), "job",
                context -> null,
                result -> applyCount.incrementAndGet()));
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.FAILED, nullReturn.state());
        assertEquals(RuntimeCodes.BACKGROUND_FAILURE, nullReturn.code());
        assertEquals(0, applyCount.get());
        assertEquals(0, f.service.activeCount());
        assertTrue(f.service.isIdle());
        assertEquals(2, f.log.events.size());
        for (DomainEvent event : f.log.events) {
            assertEquals("FAILED", event.fields().get("state"));
            assertEquals(RuntimeCodes.BACKGROUND_FAILURE, event.fields().get("code"));
        }

        AsyncHandle next = f.service.submit(new AsyncRequest<>(
                "job:after", Generation.initial(), 1L, 1L, Budget.unlimited(), "job",
                context -> 1,
                result -> applyCount.incrementAndGet()));
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.APPLIED, next.state());
        assertEquals(1, applyCount.get());
        assertTrue(f.service.isIdle());
    }

    @Test
    void applyFailureBecomesFailedWithApplyCodeAndNoRetry() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(2L);
        f.revision.set(4L);
        AtomicInteger computed = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        AsyncHandle handle = f.service.submit(new AsyncRequest<>(
                "job:apply-fail", Generation.initial(), 2L, 4L, Budget.unlimited(), "apply",
                context -> {
                    computed.incrementAndGet();
                    return 7;
                },
                result -> {
                    applied.incrementAndGet();
                    throw new IllegalArgumentException("apply failed");
                }));
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.FAILED, handle.state());
        assertEquals(AsyncCodes.APPLY_FAILED, handle.code());
        assertEquals(1, computed.get());
        assertEquals(1, applied.get());
        assertEquals(1, f.log.events.size());
        assertEquals("FAILED", f.log.events.get(0).fields().get("state"));
        assertEquals(AsyncCodes.APPLY_FAILED, f.log.events.get(0).fields().get("code"));
        assertTrue(f.service.isIdle());

        AsyncHandle next = f.service.submit(new AsyncRequest<>(
                "job:after-apply-fail", Generation.initial(), 2L, 4L, Budget.unlimited(), "apply",
                context -> 8,
                result -> applied.incrementAndGet()));
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.APPLIED, next.state());
        assertEquals(2, applied.get());
        assertEquals(2, f.log.events.size());
    }

    @Test
    void executorFailureRejectsHandleWithoutEventAndAllowsRetry() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(2);
        f.worldRevision.set(1L);
        f.revision.set(1L);
        f.executor.throwNext = true;
        AtomicInteger computed = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        AsyncRequest<Integer> request = new AsyncRequest<>(
                "job:retry", Generation.initial(), 1L, 1L, Budget.unlimited(), "job",
                context -> {
                    computed.incrementAndGet();
                    return 3;
                },
                result -> applied.incrementAndGet());
        AsyncHandle rejected = f.service.submit(request);
        assertEquals(AsyncState.REJECTED, rejected.state());
        assertEquals(RuntimeCodes.EXECUTOR_REJECTED, rejected.code());
        assertTrue(rejected.isDone());
        assertEquals("async-1", rejected.operationId());
        assertEquals(0, computed.get());
        assertEquals(0, applied.get());
        assertEquals(0, f.service.activeCount());
        assertTrue(f.service.isIdle());
        assertTrue(f.log.events.isEmpty());
        assertEquals(0, f.executor.pending());

        AsyncHandle retried = f.service.submit(request);
        assertEquals("async-2", retried.operationId());
        assertEquals(AsyncState.QUEUED, retried.state());
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.APPLIED, retried.state());
        assertEquals(1, computed.get());
        assertEquals(1, applied.get());
        assertEquals(1, f.log.events.size());
    }

    @Test
    void mainThreadDeliveryFailureFailsHandleWithoutReadingTickerOrEvent() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(2);
        f.worldRevision.set(1L);
        f.revision.set(1L);
        f.main.throwNext = true;
        AtomicInteger computed = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        AsyncHandle handle = f.service.submit(new AsyncRequest<>(
                "job:delivery-fail", Generation.initial(), 1L, 1L, Budget.unlimited(), "job",
                context -> {
                    computed.incrementAndGet();
                    return 5;
                },
                result -> applied.incrementAndGet()));
        f.runWorker();
        assertEquals(1, computed.get());
        assertEquals(0, applied.get());
        assertEquals(AsyncState.FAILED, handle.state());
        assertEquals(RuntimeCodes.BACKGROUND_FAILURE, handle.code());
        assertEquals(0, f.service.activeCount());
        assertTrue(f.service.isIdle());
        assertTrue(f.log.events.isEmpty());
        assertEquals(0, f.main.pending());
    }

    @Test
    void mainThreadOnlyOperationsRejectOtherThreadWithoutMutation() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(2);
        f.worldRevision.set(1L);
        f.revision.set(1L);
        AtomicInteger computed = new AtomicInteger();
        AsyncRequest<Integer> request = new AsyncRequest<>(
                "job:main", Generation.initial(), 1L, 1L, Budget.unlimited(), "job",
                context -> {
                    computed.incrementAndGet();
                    return 1;
                },
                result -> { });
        AsyncHandle handle = f.service.submit(request);
        f.main.main = false;
        try {
            MainThreadViolation submitFailure = assertThrows(MainThreadViolation.class,
                    () -> f.service.submit(new AsyncRequest<>(
                            "job:other", Generation.initial(), 1L, 1L, Budget.unlimited(), "job",
                            context -> 2, result -> { })));
            assertEquals(RuntimeCodes.MAIN_THREAD_VIOLATION, submitFailure.code());
            MainThreadViolation cancelFailure = assertThrows(MainThreadViolation.class, handle::cancel);
            assertEquals(RuntimeCodes.MAIN_THREAD_VIOLATION, cancelFailure.code());
            MainThreadViolation staleFailure = assertThrows(MainThreadViolation.class,
                    () -> f.service.cancelStale(Generation.initial()));
            assertEquals(RuntimeCodes.MAIN_THREAD_VIOLATION, staleFailure.code());
            MainThreadViolation allFailure = assertThrows(MainThreadViolation.class, f.service::cancelAll);
            assertEquals(RuntimeCodes.MAIN_THREAD_VIOLATION, allFailure.code());
            MainThreadViolation closeFailure = assertThrows(MainThreadViolation.class, f.service::close);
            assertEquals(RuntimeCodes.MAIN_THREAD_VIOLATION, closeFailure.code());
        } finally {
            f.main.main = true;
        }
        assertEquals(AsyncState.QUEUED, handle.state());
        assertEquals(1, f.service.activeCount());
        assertEquals(1, f.executor.pending());
        assertFalse(f.service.isClosed());
        assertTrue(f.log.events.isEmpty());
        assertEquals(0, computed.get());
        assertTrue(handle.cancel());
        f.service.close();
    }

    @Test
    void applyMayReenterSubmitWithoutLosingCurrentAppliedState() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(5L);
        f.revision.set(1L);
        f.ticker.set(20L);
        AtomicReference<AsyncHandle> outer = new AtomicReference<>();
        AtomicReference<AsyncHandle> inner = new AtomicReference<>();
        AtomicReference<AsyncState> outerStateDuringApply = new AtomicReference<>();
        AtomicInteger innerApplied = new AtomicInteger();
        AsyncHandle handle = f.service.submit(new AsyncRequest<>(
                "job:outer", Generation.initial(), 5L, 1L, Budget.unlimited(), "outer",
                context -> "outer-value",
                result -> {
                    outerStateDuringApply.set(outer.get().state());
                    f.revision.set(2L);
                    inner.set(f.service.submit(new AsyncRequest<>(
                            "job:inner", Generation.initial(), 5L, 2L, Budget.unlimited(), "inner",
                            context -> "inner-value",
                            innerResult -> innerApplied.incrementAndGet())));
                }));
        outer.set(handle);
        f.runWorker();
        assertEquals(1, f.main.pending());
        f.main.drain();
        assertEquals(AsyncState.APPLYING, outerStateDuringApply.get());
        assertEquals(AsyncState.APPLIED, handle.state());
        assertEquals(AsyncState.QUEUED, inner.get().state());
        assertEquals(1, f.service.activeCount());
        assertEquals(1, f.executor.pending());
        assertEquals(1, f.log.events.size());
        assertEquals("async-1", f.log.events.get(0).aggregateId());
        assertEquals("APPLIED", f.log.events.get(0).fields().get("state"));

        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.APPLIED, inner.get().state());
        assertEquals(1, innerApplied.get());
        assertTrue(f.service.isIdle());
        assertEquals(2, f.log.events.size());
        assertEquals("async-2", f.log.events.get(1).aggregateId());
        assertTrue(handle.isDone());
        assertEquals(AsyncState.APPLIED, handle.state());
    }

    @Test
    void closedOrThrowingEventBusIsObservedButNeverBreaksTaskLifecycle() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(1L);
        f.revision.set(1L);
        AtomicInteger applied = new AtomicInteger();
        f.bus.close();
        AsyncHandle closedBusTask = f.service.submit(new AsyncRequest<>(
                "job:closed-bus", Generation.initial(), 1L, 1L, Budget.unlimited(), "job",
                context -> 1,
                result -> applied.incrementAndGet()));
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.APPLIED, closedBusTask.state());
        assertTrue(f.log.events.isEmpty());
        assertEquals(1, applied.get());

        ThrowingBus throwingBus = new ThrowingBus();
        AsyncTestSupport.ManualExecutor executor = new AsyncTestSupport.ManualExecutor();
        AsyncTestSupport.ManualMainThread main = new AsyncTestSupport.ManualMainThread(true);
        AsyncTestSupport.FixedTicker ticker = new AsyncTestSupport.FixedTicker(1L);
        AsyncTestSupport.ManualClock clock = new AsyncTestSupport.ManualClock(0L, 0L);
        DefaultAsyncTaskService service = new DefaultAsyncTaskService(executor, main, ticker, clock,
                new GenerationSource(), () -> 1L, () -> 1L, throwingBus, 2);
        AsyncHandle throwingBusTask = service.submit(new AsyncRequest<>(
                "job:throwing-bus", Generation.initial(), 1L, 1L, Budget.unlimited(), "job",
                context -> 2,
                result -> applied.incrementAndGet()));
        main.main = false;
        executor.runNext();
        main.main = true;
        main.drain();
        assertEquals(AsyncState.APPLIED, throwingBusTask.state());
        assertEquals(2, applied.get());
        assertTrue(throwingBus.publishAttempts > 0);
        assertTrue(service.isIdle());
    }

    private static final class ThrowingBus implements DomainEventBus {
        int publishAttempts;

        @Override
        public PublishResult publish(com.gtnhrts.rts.core.event.EventDraft event) {
            publishAttempts++;
            throw new IllegalStateException("event sink failed");
        }

        @Override
        public void subscribe(SubscriptionId id, Set<String> topics, EventSubscriber subscriber) {
        }

        @Override
        public boolean unsubscribe(SubscriptionId id) {
            return false;
        }

        @Override
        public long lastSeq() {
            return 0L;
        }

        @Override
        public void close() {
        }

        @Override
        public boolean isClosed() {
            return false;
        }
    }
}

final class AsyncTestSupport {

    private AsyncTestSupport() {
    }

    static final class ManualExecutor implements Executor {
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        final List<String> labels = new ArrayList<>();
        boolean throwNext;
        int shutdowns;

        @Override
        public void execute(String label, Runnable task) {
            labels.add(label);
            if (throwNext) {
                throwNext = false;
                throw new IllegalStateException("executor rejected");
            }
            tasks.addLast(task);
        }

        @Override
        public void shutdown() {
            shutdowns++;
        }

        int pending() {
            return tasks.size();
        }

        void runNext() {
            Runnable task = tasks.pollFirst();
            if (task == null) {
                throw new AssertionError("no queued executor task");
            }
            task.run();
        }
    }

    static final class ManualMainThread implements MainThread {
        volatile boolean main;
        final ArrayDeque<Runnable> queue = new ArrayDeque<>();
        boolean throwNext;

        ManualMainThread(boolean main) {
            this.main = main;
        }

        @Override
        public boolean isMainThread() {
            return main;
        }

        @Override
        public void execute(Runnable task) {
            if (throwNext) {
                throwNext = false;
                throw new IllegalStateException("main-thread dispatch rejected");
            }
            queue.addLast(task);
        }

        int pending() {
            return queue.size();
        }

        void drain() {
            while (!queue.isEmpty()) {
                queue.removeFirst().run();
            }
        }
    }

    static final class FixedTicker implements Ticker {
        private long tick;

        FixedTicker(long tick) {
            this.tick = tick;
        }

        @Override
        public long tick() {
            return tick;
        }

        void set(long tick) {
            this.tick = tick;
        }
    }

    static final class ManualClock implements Clock {
        private long epochMillis;
        private long monotonicNanos;

        ManualClock(long epochMillis, long monotonicNanos) {
            this.epochMillis = epochMillis;
            this.monotonicNanos = monotonicNanos;
        }

        @Override
        public long epochMillis() {
            return epochMillis;
        }

        @Override
        public long monotonicNanos() {
            return monotonicNanos;
        }

        void advanceMillis(long millis) {
            epochMillis += millis;
            monotonicNanos += millis * 1_000_000L;
        }
    }

    static final class EventLog implements EventSubscriber {
        final List<DomainEvent> events = new ArrayList<>();

        @Override
        public void onEvent(DomainEvent event) {
            events.add(event);
        }
    }

    static final class Fixture {
        final ManualExecutor executor = new ManualExecutor();
        final ManualMainThread main = new ManualMainThread(true);
        final FixedTicker ticker = new FixedTicker(0L);
        final ManualClock clock = new ManualClock(0L, 0L);
        final GenerationSource generations = new GenerationSource();
        final java.util.concurrent.atomic.AtomicLong worldRevision =
                new java.util.concurrent.atomic.AtomicLong(0L);
        final java.util.concurrent.atomic.AtomicLong revision =
                new java.util.concurrent.atomic.AtomicLong(0L);
        final InMemoryEventBus bus = new InMemoryEventBus();
        final EventLog log = new EventLog();
        final DefaultAsyncTaskService service;

        Fixture(int maxPending) {
            bus.subscribe(new SubscriptionId("async-test"), Set.of(EventTopics.ASYNC), log);
            service = new DefaultAsyncTaskService(executor, main, ticker, clock, generations,
                    worldRevision::get, revision::get, bus, maxPending);
        }

        void runWorker() {
            main.main = false;
            try {
                executor.runNext();
            } finally {
                main.main = true;
            }
        }

        void completeWorkerOnMain() {
            runWorker();
            main.drain();
        }
    }
}
