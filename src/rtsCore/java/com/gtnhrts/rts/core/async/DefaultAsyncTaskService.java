package com.gtnhrts.rts.core.async;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.core.event.DomainEventBus;
import com.gtnhrts.rts.core.event.EventDraft;
import com.gtnhrts.rts.core.event.EventTopics;
import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.CancelSource;
import com.gtnhrts.rts.core.runtime.Clock;
import com.gtnhrts.rts.core.runtime.Executor;
import com.gtnhrts.rts.core.runtime.Generation;
import com.gtnhrts.rts.core.runtime.GenerationSource;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.RuntimeCodes;
import com.gtnhrts.rts.core.runtime.Ticker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Single-instance background computation coordinator. Workers only compute; result validation,
 * application, cancellation decisions and terminal events are serialized on the main thread.
 */
public final class DefaultAsyncTaskService implements AsyncTaskService {

    private final Executor executor;
    private final MainThread mainThread;
    private final Ticker ticker;
    private final Clock clock;
    private final GenerationSource generations;
    private final LongSupplier worldRevision;
    private final LongSupplier revision;
    private final DomainEventBus events;
    private final int maxPending;

    private final Object lock = new Object();
    private final Map<String, List<Entry<?>>> entriesByKey = new LinkedHashMap<>();
    private int activeCount;
    private long nextSeq;
    private volatile boolean closed;

    public DefaultAsyncTaskService(
            Executor executor,
            MainThread mainThread,
            Ticker ticker,
            Clock clock,
            GenerationSource generations,
            LongSupplier worldRevision,
            LongSupplier revision,
            DomainEventBus events,
            int maxPending) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
        this.ticker = Objects.requireNonNull(ticker, "ticker");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.generations = Objects.requireNonNull(generations, "generations");
        this.worldRevision = Objects.requireNonNull(worldRevision, "worldRevision");
        this.revision = Objects.requireNonNull(revision, "revision");
        this.events = Objects.requireNonNull(events, "events");
        if (maxPending < 1) {
            throw new IllegalArgumentException("maxPending must be >= 1");
        }
        this.maxPending = maxPending;
    }

    @Override
    public <T> AsyncHandle submit(AsyncRequest<T> request) {
        mainThread.assertMainThread("async.submit");
        Objects.requireNonNull(request, "request");

        final Entry<T> entry;
        Entry<?> superseded = null;
        synchronized (lock) {
            long seq = ++nextSeq;
            if (closed || activeCount >= maxPending) {
                Entry<T> rejected = new Entry<>(seq, request, ticker.tick(), clock.monotonicNanos(),
                        AsyncState.REJECTED, AsyncCodes.QUEUE_FULL, false);
                rejected.request = null;
                return rejected;
            }
            List<Entry<?>> history = entriesByKey.computeIfAbsent(
                    request.operationKey(), ignored -> new ArrayList<>());
            for (int index = history.size() - 1; index >= 0; index--) {
                Entry<?> existing = history.get(index);
                if (existing.matches(request)) {
                    return existing;
                }
            }
            Entry<?> active = null;
            for (int index = history.size() - 1; index >= 0; index--) {
                Entry<?> existing = history.get(index);
                if (existing.state().isActive()) {
                    active = existing;
                    break;
                }
            }
            if (active != null) {
                AsyncState activeState = active.state();
                if (activeState == AsyncState.QUEUED) {
                    active.cancelSource.cancel();
                    terminateLocked(active, AsyncState.DISCARDED, AsyncCodes.SUPERSEDED,
                            ticker.tick(), true);
                    superseded = active;
                } else if (activeState == AsyncState.RUNNING) {
                    if (!active.superseded) {
                        active.superseded = true;
                        active.cancelSource.cancel();
                    }
                }
                // APPLYING is not disturbed: apply callbacks may reentrantly submit new work.
            }
            entry = new Entry<>(seq, request, ticker.tick(), clock.monotonicNanos(),
                    AsyncState.QUEUED, "", true);
            history.add(entry);
            activeCount++;
        }

        if (superseded != null) {
            publishPending(superseded);
        }

        boolean shouldRun;
        synchronized (lock) {
            shouldRun = entry.active && entry.state() == AsyncState.QUEUED;
        }
        if (shouldRun) {
            try {
                executor.execute(request.label(), () -> runWorker(entry));
            } catch (Throwable failure) {
                rejectDispatch(entry);
            }
        }
        return entry;
    }

    @Override
    public int activeCount() {
        synchronized (lock) {
            return activeCount;
        }
    }

    @Override
    public boolean isIdle() {
        synchronized (lock) {
            return activeCount == 0;
        }
    }

    @Override
    public int cancelStale(Generation current) {
        mainThread.assertMainThread("async.cancelStale");
        Objects.requireNonNull(current, "current");
        List<Entry<?>> terminalEvents = new ArrayList<>();
        List<Entry<?>> removals = new ArrayList<>();
        int affected = 0;
        synchronized (lock) {
            for (List<Entry<?>> history : entriesByKey.values()) {
                for (Entry<?> entry : history) {
                    AsyncState state = entry.state();
                    if ((state != AsyncState.QUEUED && state != AsyncState.RUNNING)
                            || entry.generation.matches(current)) {
                        continue;
                    }
                    if (state == AsyncState.QUEUED) {
                        entry.forcedStale = true;
                        terminateLocked(entry, AsyncState.DISCARDED, RuntimeCodes.STALE_GENERATION,
                                ticker.tick(), true);
                        if (closed) {
                            removals.add(entry);
                        }
                        terminalEvents.add(entry);
                        affected++;
                    } else if (!entry.forcedStale && !entry.superseded && !entry.cancelRequested) {
                        entry.forcedStale = true;
                        entry.cancelSource.cancel();
                        affected++;
                    }
                }
            }
            for (Entry<?> entry : removals) {
                removeLocked(entry);
            }
        }
        publishAll(terminalEvents);
        return affected;
    }

    @Override
    public void cancelAll() {
        mainThread.assertMainThread("async.cancelAll");
        List<Entry<?>> terminalEvents = new ArrayList<>();
        List<Entry<?>> removals = new ArrayList<>();
        synchronized (lock) {
            for (List<Entry<?>> history : entriesByKey.values()) {
                for (Entry<?> entry : history) {
                    AsyncState state = entry.state();
                    if (state == AsyncState.QUEUED) {
                        entry.cancelRequested = true;
                        terminateLocked(entry, AsyncState.CANCELLED, AsyncCodes.CANCELLED,
                                ticker.tick(), true);
                        if (closed) {
                            removals.add(entry);
                        }
                        terminalEvents.add(entry);
                    } else if (state == AsyncState.RUNNING) {
                        if (!entry.superseded) {
                            entry.cancelRequested = true;
                        }
                        entry.cancelSource.cancel();
                    }
                }
            }
            for (Entry<?> entry : removals) {
                removeLocked(entry);
            }
        }
        publishAll(terminalEvents);
    }

    @Override
    public void close() {
        mainThread.assertMainThread("async.close");
        List<Entry<?>> terminalEvents = new ArrayList<>();
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            List<Entry<?>> removals = new ArrayList<>();
            for (List<Entry<?>> history : entriesByKey.values()) {
                for (Entry<?> entry : history) {
                    AsyncState state = entry.state();
                    if (state == AsyncState.QUEUED) {
                        entry.cancelRequested = true;
                        terminateLocked(entry, AsyncState.CANCELLED, AsyncCodes.CANCELLED,
                                ticker.tick(), true);
                        terminalEvents.add(entry);
                        removals.add(entry);
                    } else if (state == AsyncState.RUNNING) {
                        if (!entry.superseded) {
                            entry.cancelRequested = true;
                        }
                        entry.cancelSource.cancel();
                    } else if (state.isTerminal()) {
                        removals.add(entry);
                    }
                }
            }
            for (Entry<?> entry : removals) {
                removeLocked(entry);
            }
        }
        publishAll(terminalEvents);
    }

    @Override
    public boolean isClosed() {
        return closed;
    }

    private <T> void runWorker(Entry<T> entry) {
        final AsyncRequest<T> request;
        synchronized (lock) {
            if (entry.state() != AsyncState.QUEUED || entry.request == null) {
                return;
            }
            entry.snapshot = new Snapshot(AsyncState.RUNNING, "");
            request = entry.request;
        }
        T value = null;
        boolean computeFailed = false;
        try {
            AsyncContext context = new Context(entry.operationKey, entry.generation,
                    entry.worldRevision, entry.revision, entry.submittedTick,
                    request.budget(), entry.cancelSource);
            value = request.compute().compute(context);
        } catch (Throwable failure) {
            computeFailed = true;
        }
        final T computed = value;
        final boolean failed = computeFailed;
        try {
            mainThread.execute(() -> finish(entry, computed, failed));
        } catch (Throwable failure) {
            synchronized (lock) {
                if (!entry.state().isTerminal()) {
                    terminateLocked(entry, AsyncState.FAILED, RuntimeCodes.BACKGROUND_FAILURE,
                            0L, false);
                    if (closed) {
                        removeLocked(entry);
                    }
                }
            }
        }
    }

    private <T> void finish(Entry<T> entry, T value, boolean computeFailed) {
        boolean applying = false;
        AsyncRequest<T> request = null;
        long completedTick = 0L;
        synchronized (lock) {
            if (entry.state().isTerminal()) {
                return;
            }
            if (entry.superseded) {
                completedTick = ticker.tick();
                terminateLocked(entry, AsyncState.DISCARDED, AsyncCodes.SUPERSEDED, completedTick, true);
            } else if (entry.cancelRequested) {
                completedTick = ticker.tick();
                terminateLocked(entry, AsyncState.CANCELLED, AsyncCodes.CANCELLED, completedTick, true);
            } else if (computeFailed || value == null) {
                completedTick = ticker.tick();
                terminateLocked(entry, AsyncState.FAILED, RuntimeCodes.BACKGROUND_FAILURE,
                        completedTick, true);
            } else if (entry.request == null || entry.request.budget().exhausted()) {
                completedTick = ticker.tick();
                terminateLocked(entry, AsyncState.DISCARDED, RuntimeCodes.BUDGET_EXHAUSTED,
                        completedTick, true);
            } else if (entry.forcedStale || !generations.isCurrent(entry.generation)
                    || worldRevision.getAsLong() != entry.worldRevision
                    || revision.getAsLong() != entry.revision) {
                completedTick = ticker.tick();
                terminateLocked(entry, AsyncState.DISCARDED, RuntimeCodes.STALE_GENERATION,
                        completedTick, true);
            } else {
                entry.snapshot = new Snapshot(AsyncState.APPLYING, "");
                completedTick = ticker.tick();
                entry.completedTick = completedTick;
                request = entry.request;
                applying = true;
            }
            if (!applying && closed) {
                removeLocked(entry);
            }
        }

        if (applying) {
            boolean applyFailed = false;
            try {
                AsyncResult<T> result = new AsyncResult<>(
                        entry.operationId, entry.operationKey, value, entry.generation,
                        entry.worldRevision, entry.revision, entry.submittedTick, completedTick);
                request.apply().apply(result);
            } catch (Throwable failure) {
                applyFailed = true;
            }
            synchronized (lock) {
                terminateLocked(entry, applyFailed ? AsyncState.FAILED : AsyncState.APPLIED,
                        applyFailed ? AsyncCodes.APPLY_FAILED : "", completedTick, true);
                if (closed) {
                    removeLocked(entry);
                }
            }
        }
        publishPending(entry);
    }

    private void rejectDispatch(Entry<?> entry) {
        synchronized (lock) {
            if (!entry.active || entry.state() != AsyncState.QUEUED) {
                return;
            }
            entry.snapshot = new Snapshot(AsyncState.REJECTED, RuntimeCodes.EXECUTOR_REJECTED);
            entry.active = false;
            activeCount--;
            entry.request = null;
            removeLocked(entry);
        }
    }

    private boolean cancelEntry(Entry<?> entry) {
        mainThread.assertMainThread("async.cancel");
        boolean queuedCancelled = false;
        synchronized (lock) {
            AsyncState state = entry.state();
            if (state == AsyncState.QUEUED) {
                entry.cancelRequested = true;
                terminateLocked(entry, AsyncState.CANCELLED, AsyncCodes.CANCELLED,
                        ticker.tick(), true);
                if (closed) {
                    removeLocked(entry);
                }
                queuedCancelled = true;
            } else if (state == AsyncState.RUNNING) {
                if (entry.superseded || entry.cancelRequested || entry.forcedStale) {
                    return false;
                }
                entry.cancelRequested = true;
                entry.cancelSource.cancel();
                return true;
            } else {
                return false;
            }
        }
        if (queuedCancelled) {
            publishPending(entry);
        }
        return queuedCancelled;
    }

    private void terminateLocked(
            Entry<?> entry, AsyncState state, String code, long completedTick, boolean emitEvent) {
        entry.completedTick = completedTick;
        entry.snapshot = new Snapshot(state, code);
        if (entry.active) {
            entry.active = false;
            activeCount--;
        }
        entry.request = null;
        if (emitEvent) {
            entry.eventPending = true;
        }
    }

    private void removeLocked(Entry<?> entry) {
        List<Entry<?>> history = entriesByKey.get(entry.operationKey);
        if (history == null) {
            return;
        }
        history.remove(entry);
        if (history.isEmpty()) {
            entriesByKey.remove(entry.operationKey);
        }
    }

    private void publishAll(List<Entry<?>> entries) {
        for (Entry<?> entry : entries) {
            publishPending(entry);
        }
    }

    private void publishPending(Entry<?> entry) {
        if (!entry.eventPending) {
            return;
        }
        entry.eventPending = false;
        try {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("operationKey", entry.operationKey);
            fields.put("state", entry.state().name());
            fields.put("code", entry.code());
            fields.put("label", entry.label);
            fields.put("submittedTick", Long.toString(entry.submittedTick));
            fields.put("completedTick", Long.toString(entry.completedTick));
            long elapsedNanos = clock.monotonicNanos() - entry.submittedNanos;
            long elapsedMillis = elapsedNanos <= 0L ? 0L : elapsedNanos / 1_000_000L;
            fields.put("elapsedMs", Long.toString(elapsedMillis));
            EventDraft draft = new EventDraft(entry.completedTick, EventTopics.ASYNC,
                    entry.operationId, 1L, fields);
            events.publish(draft);
        } catch (Throwable ignored) {
            // Event publication is observational only and never changes the handle or result.
        }
    }

    private record Snapshot(AsyncState state, String code) {
    }

    private static final class Context implements AsyncContext {

        private final String operationKey;
        private final Generation generation;
        private final long worldRevision;
        private final long revision;
        private final long submittedTick;
        private final Budget budget;
        private final CancelSource cancelSource;

        Context(String operationKey, Generation generation, long worldRevision, long revision,
                long submittedTick, Budget budget, CancelSource cancelSource) {
            this.operationKey = operationKey;
            this.generation = generation;
            this.worldRevision = worldRevision;
            this.revision = revision;
            this.submittedTick = submittedTick;
            this.budget = budget;
            this.cancelSource = cancelSource;
        }

        @Override
        public String operationKey() {
            return operationKey;
        }

        @Override
        public Generation generation() {
            return generation;
        }

        @Override
        public long worldRevision() {
            return worldRevision;
        }

        @Override
        public long revision() {
            return revision;
        }

        @Override
        public long submittedTick() {
            return submittedTick;
        }

        @Override
        public Budget budget() {
            return budget;
        }

        @Override
        public CancelToken cancelToken() {
            return cancelSource.token();
        }
    }

    private final class Entry<T> implements AsyncHandle {

        private final String operationId;
        private final String operationKey;
        private final Generation generation;
        private final long worldRevision;
        private final long revision;
        private final String label;
        private final long submittedTick;
        private final long submittedNanos;
        private final CancelSource cancelSource = new CancelSource();

        private volatile Snapshot snapshot;
        private AsyncRequest<T> request;
        private boolean active;
        private boolean superseded;
        private boolean cancelRequested;
        private boolean forcedStale;
        private boolean eventPending;
        private long completedTick;

        Entry(long seq, AsyncRequest<T> request, long submittedTick, long submittedNanos,
                AsyncState initialState, String initialCode, boolean active) {
            this.operationId = "async-" + seq;
            this.operationKey = request.operationKey();
            this.generation = request.generation();
            this.worldRevision = request.worldRevision();
            this.revision = request.revision();
            this.label = request.label();
            this.submittedTick = submittedTick;
            this.submittedNanos = submittedNanos;
            this.request = request;
            this.snapshot = new Snapshot(initialState, initialCode);
            this.active = active;
        }

        boolean matches(AsyncRequest<?> candidate) {
            return generation.equals(candidate.generation())
                    && worldRevision == candidate.worldRevision()
                    && revision == candidate.revision();
        }

        @Override
        public String operationId() {
            return operationId;
        }

        @Override
        public String operationKey() {
            return operationKey;
        }

        @Override
        public AsyncState state() {
            return snapshot.state();
        }

        @Override
        public String code() {
            return snapshot.code();
        }

        @Override
        public boolean isDone() {
            return snapshot.state().isTerminal();
        }

        @Override
        public boolean cancel() {
            return cancelEntry(this);
        }
    }
}
