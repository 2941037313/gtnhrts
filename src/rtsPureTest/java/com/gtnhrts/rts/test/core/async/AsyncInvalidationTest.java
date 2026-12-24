package com.gtnhrts.rts.test.core.async;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.async.AsyncHandle;
import com.gtnhrts.rts.core.async.AsyncRequest;
import com.gtnhrts.rts.core.async.AsyncState;
import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Generation;
import com.gtnhrts.rts.core.runtime.RuntimeCodes;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class AsyncInvalidationTest {

    @Test
    void generationAdvanceBeforeFinishDiscardsWithoutApply() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        AtomicInteger applied = new AtomicInteger();
        AsyncHandle handle = f.service.submit(new AsyncRequest<>(
                "stale:generation", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> "computed",
                result -> applied.incrementAndGet()));
        f.runWorker();
        assertEquals(AsyncState.RUNNING, handle.state());
        assertEquals("", handle.code());
        f.generations.advance();
        f.main.drain();

        assertEquals(AsyncState.DISCARDED, handle.state());
        assertEquals(RuntimeCodes.STALE_GENERATION, handle.code());
        assertTrue(handle.isDone());
        assertEquals(0, applied.get());
        assertTrue(f.service.isIdle());
        assertEquals(0, f.service.activeCount());
        assertEquals(1, f.log.events.size());
        assertEquals("DISCARDED", f.log.events.get(0).fields().get("state"));
        assertEquals(RuntimeCodes.STALE_GENERATION, f.log.events.get(0).fields().get("code"));
    }

    @Test
    void worldRevisionOrRevisionChangeBeforeFinishDiscardsWithoutApply() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(10L);
        f.revision.set(2L);
        AtomicInteger applied = new AtomicInteger();

        AsyncHandle worldTask = f.service.submit(new AsyncRequest<>(
                "stale:world", Generation.initial(), 10L, 2L, Budget.unlimited(), "plan",
                context -> "world-result",
                result -> applied.incrementAndGet()));
        f.runWorker();
        f.worldRevision.set(11L);
        f.main.drain();
        assertEquals(AsyncState.DISCARDED, worldTask.state());
        assertEquals(RuntimeCodes.STALE_GENERATION, worldTask.code());
        assertEquals(0, applied.get());

        AsyncHandle revisionTask = f.service.submit(new AsyncRequest<>(
                "stale:revision", Generation.initial(), 11L, 2L, Budget.unlimited(), "plan",
                context -> "revision-result",
                result -> applied.incrementAndGet()));
        f.runWorker();
        f.revision.set(3L);
        f.main.drain();
        assertEquals(AsyncState.DISCARDED, revisionTask.state());
        assertEquals(RuntimeCodes.STALE_GENERATION, revisionTask.code());
        assertEquals(0, applied.get());
        assertTrue(f.service.isIdle());
        assertEquals(2, f.log.events.size());
        for (int index = 0; index < 2; index++) {
            assertEquals("DISCARDED", f.log.events.get(index).fields().get("state"));
            assertEquals(RuntimeCodes.STALE_GENERATION, f.log.events.get(index).fields().get("code"));
        }
    }

    @Test
    void cancelStaleQueuedTaskTerminatesImmediatelyAndLeavesCurrentGenerationWorking() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        AtomicInteger oldCompute = new AtomicInteger();
        AtomicInteger oldApply = new AtomicInteger();
        AtomicInteger currentCompute = new AtomicInteger();
        AtomicInteger currentApply = new AtomicInteger();
        AsyncHandle oldTask = f.service.submit(new AsyncRequest<>(
                "stale:queued-old", Generation.initial(), 0L, 0L, Budget.unlimited(), "old",
                context -> {
                    oldCompute.incrementAndGet();
                    return "old";
                },
                result -> oldApply.incrementAndGet()));
        f.generations.advance();
        AsyncHandle currentTask = f.service.submit(new AsyncRequest<>(
                "stale:queued-current", Generation.of(1L), 0L, 0L, Budget.unlimited(), "current",
                context -> {
                    currentCompute.incrementAndGet();
                    return "current";
                },
                result -> currentApply.incrementAndGet()));
        assertEquals(AsyncState.QUEUED, oldTask.state());
        assertEquals(AsyncState.QUEUED, currentTask.state());
        assertEquals(2, f.service.activeCount());

        assertEquals(1, f.service.cancelStale(Generation.of(1L)));
        assertEquals(AsyncState.DISCARDED, oldTask.state());
        assertEquals(RuntimeCodes.STALE_GENERATION, oldTask.code());
        assertTrue(oldTask.isDone());
        assertEquals(AsyncState.QUEUED, currentTask.state());
        assertEquals("", currentTask.code());
        assertEquals(1, f.service.activeCount());
        assertEquals(1, f.log.events.size());
        assertEquals(oldTask.operationId(), f.log.events.get(0).aggregateId());
        assertEquals(0, oldCompute.get());
        assertEquals(0, oldApply.get());
        assertEquals(0, f.service.cancelStale(Generation.of(1L)));
        assertEquals(1, f.log.events.size());

        f.runWorker();
        assertEquals(0, oldCompute.get());
        assertEquals(0, oldApply.get());
        assertEquals(AsyncState.QUEUED, currentTask.state());
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.APPLIED, currentTask.state());
        assertEquals(1, currentCompute.get());
        assertEquals(1, currentApply.get());
        assertTrue(f.service.isIdle());
        assertEquals(2, f.log.events.size());
        assertEquals("APPLIED", f.log.events.get(1).fields().get("state"));
    }

    @Test
    void cancelStaleRunningTaskCancelsCooperativelyAndCountsOnlyOnce() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        AtomicInteger applied = new AtomicInteger();
        AtomicReferenceHolder token = new AtomicReferenceHolder();
        AsyncHandle handle = f.service.submit(new AsyncRequest<>(
                "stale:running", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> {
                    token.token = context.cancelToken();
                    return "computed";
                },
                result -> applied.incrementAndGet()));
        f.runWorker();
        assertEquals(AsyncState.RUNNING, handle.state());
        assertFalse(token.token.isCancelled());
        f.generations.advance();

        assertEquals(1, f.service.cancelStale(Generation.of(1L)));
        assertEquals(AsyncState.RUNNING, handle.state());
        assertEquals("", handle.code());
        assertTrue(token.token.isCancelled());
        assertFalse(handle.cancel());
        assertEquals(0, f.service.cancelStale(Generation.of(1L)));
        assertEquals(1, f.service.activeCount());
        assertTrue(f.log.events.isEmpty());

        f.main.drain();
        assertEquals(AsyncState.DISCARDED, handle.state());
        assertEquals(RuntimeCodes.STALE_GENERATION, handle.code());
        assertEquals(0, applied.get());
        assertTrue(f.service.isIdle());
        assertEquals(1, f.log.events.size());
        assertEquals(0, f.service.cancelStale(Generation.of(1L)));
        assertFalse(handle.cancel());
        assertEquals(1, f.log.events.size());
    }

    private static final class AtomicReferenceHolder {
        com.gtnhrts.rts.api.core.CancelToken token;
    }
}
