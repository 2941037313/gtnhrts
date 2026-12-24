package com.gtnhrts.rts.test.core.async;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.core.async.AsyncCodes;
import com.gtnhrts.rts.core.async.AsyncHandle;
import com.gtnhrts.rts.core.async.AsyncRequest;
import com.gtnhrts.rts.core.async.AsyncState;
import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Generation;
import com.gtnhrts.rts.core.runtime.RuntimeCodes;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class AsyncCancelBudgetTest {

    @Test
    void cancelQueuedTaskIsImmediateAndIdempotent() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        AtomicInteger computed = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        AsyncHandle handle = f.service.submit(new AsyncRequest<>(
                "cancel:queued", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> {
                    computed.incrementAndGet();
                    return "value";
                },
                result -> applied.incrementAndGet()));
        assertEquals(AsyncState.QUEUED, handle.state());
        assertEquals(1, f.service.activeCount());
        assertTrue(handle.cancel());
        assertEquals(AsyncState.CANCELLED, handle.state());
        assertEquals(AsyncCodes.CANCELLED, handle.code());
        assertTrue(handle.isDone());
        assertEquals(0, f.service.activeCount());
        assertTrue(f.service.isIdle());
        assertEquals(0, computed.get());
        assertEquals(0, applied.get());
        assertEquals(1, f.log.events.size());
        assertEquals("CANCELLED", f.log.events.get(0).fields().get("state"));
        assertEquals(AsyncCodes.CANCELLED, f.log.events.get(0).fields().get("code"));

        assertFalse(handle.cancel());
        assertEquals(1, f.log.events.size());
        assertEquals(1, f.executor.pending());
        f.runWorker();
        assertEquals(0, computed.get());
        assertEquals(0, applied.get());
        assertEquals(1, f.log.events.size());
        assertTrue(f.service.isIdle());
    }

    @Test
    void cancelRunningTaskIsCooperativeAndFinishesCancelledOnce() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        AtomicInteger computed = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        AtomicReference<CancelToken> token = new AtomicReference<>();
        AsyncHandle handle = f.service.submit(new AsyncRequest<>(
                "cancel:running", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> {
                    computed.incrementAndGet();
                    token.set(context.cancelToken());
                    return "ignored-value";
                },
                result -> applied.incrementAndGet()));
        f.runWorker();
        assertEquals(AsyncState.RUNNING, handle.state());
        assertFalse(token.get().isCancelled());

        assertTrue(handle.cancel());
        assertTrue(token.get().isCancelled());
        assertEquals(AsyncState.RUNNING, handle.state());
        assertEquals("", handle.code());
        assertEquals(1, f.service.activeCount());
        assertTrue(f.log.events.isEmpty());
        assertFalse(handle.cancel());
        assertTrue(token.get().isCancelled());
        assertEquals(1, f.service.activeCount());

        f.main.drain();
        assertEquals(AsyncState.CANCELLED, handle.state());
        assertEquals(AsyncCodes.CANCELLED, handle.code());
        assertTrue(handle.isDone());
        assertEquals(1, computed.get());
        assertEquals(0, applied.get());
        assertTrue(f.service.isIdle());
        assertEquals(1, f.log.events.size());
        assertEquals("CANCELLED", f.log.events.get(0).fields().get("state"));
        assertEquals(AsyncCodes.CANCELLED, f.log.events.get(0).fields().get("code"));
        assertFalse(handle.cancel());
        assertEquals(1, f.log.events.size());
    }

    @Test
    void cancelAfterAppliedIsRejectedWithoutAnotherEvent() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        AtomicInteger applied = new AtomicInteger();
        AsyncHandle handle = f.service.submit(new AsyncRequest<>(
                "cancel:applied", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> "value",
                result -> applied.incrementAndGet()));
        f.completeWorkerOnMain();
        assertEquals(AsyncState.APPLIED, handle.state());
        assertEquals("", handle.code());
        assertEquals(1, applied.get());
        assertEquals(1, f.log.events.size());

        assertFalse(handle.cancel());
        assertEquals(AsyncState.APPLIED, handle.state());
        assertEquals(1, applied.get());
        assertEquals(1, f.log.events.size());
        assertTrue(f.service.isIdle());
    }

    @Test
    void budgetExhaustedIsDiscardedWithRunCodeAndNeverApplied() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        AtomicInteger computed = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        Budget budget = Budget.ofUnits(2L);
        AsyncHandle handle = f.service.submit(new AsyncRequest<>(
                "budget:units", Generation.initial(), 0L, 0L, budget, "plan",
                context -> {
                    computed.incrementAndGet();
                    assertTrue(context.budget().tryConsume(2L));
                    assertTrue(context.budget().exhausted());
                    return "partial-result";
                },
                result -> applied.incrementAndGet()));
        f.runWorker();
        assertEquals(AsyncState.RUNNING, handle.state());
        f.main.drain();
        assertEquals(AsyncState.DISCARDED, handle.state());
        assertEquals(RuntimeCodes.BUDGET_EXHAUSTED, handle.code());
        assertTrue(handle.isDone());
        assertEquals(1, computed.get());
        assertEquals(0, applied.get());
        assertTrue(f.service.isIdle());
        assertEquals(1, f.log.events.size());
        assertEquals("DISCARDED", f.log.events.get(0).fields().get("state"));
        assertEquals(RuntimeCodes.BUDGET_EXHAUSTED, f.log.events.get(0).fields().get("code"));
        assertFalse(handle.cancel());
    }

    @Test
    void queueFullAndClosedRejectionsDoNotComputeOrEmit() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(1);
        AtomicInteger computed = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        AsyncHandle first = f.service.submit(new AsyncRequest<>(
                "capacity:first", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> {
                    computed.incrementAndGet();
                    return 1;
                },
                result -> applied.incrementAndGet()));
        AsyncHandle full = f.service.submit(new AsyncRequest<>(
                "capacity:second", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> {
                    computed.incrementAndGet();
                    return 2;
                },
                result -> applied.incrementAndGet()));
        assertEquals(AsyncState.REJECTED, full.state());
        assertEquals(AsyncCodes.QUEUE_FULL, full.code());
        assertTrue(full.isDone());
        assertEquals(AsyncState.QUEUED, first.state());
        assertEquals(1, f.service.activeCount());
        assertEquals(1, f.executor.pending());
        assertEquals(0, computed.get());
        assertEquals(0, applied.get());
        assertTrue(f.log.events.isEmpty());

        f.service.close();
        assertTrue(f.service.isClosed());
        assertEquals(AsyncState.CANCELLED, first.state());
        assertEquals(AsyncCodes.CANCELLED, first.code());
        assertEquals(0, f.service.activeCount());
        assertTrue(f.service.isIdle());
        assertEquals(1, f.log.events.size());
        assertEquals("CANCELLED", f.log.events.get(0).fields().get("state"));
        assertEquals(AsyncCodes.CANCELLED, f.log.events.get(0).fields().get("code"));

        AsyncHandle afterClose = f.service.submit(new AsyncRequest<>(
                "capacity:after-close", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> {
                    computed.incrementAndGet();
                    return 3;
                },
                result -> applied.incrementAndGet()));
        assertEquals(AsyncState.REJECTED, afterClose.state());
        assertEquals(AsyncCodes.QUEUE_FULL, afterClose.code());
        assertTrue(afterClose.isDone());
        assertEquals(AsyncState.REJECTED, full.state());
        assertEquals(AsyncCodes.QUEUE_FULL, full.code());
        assertEquals(1, f.log.events.size());
        assertEquals(1, f.executor.pending());
        assertEquals(0, f.executor.shutdowns);

        f.service.close();
        assertEquals(1, f.log.events.size());
        assertEquals(0, f.service.activeCount());
        f.runWorker();
        assertEquals(0, computed.get());
        assertEquals(0, applied.get());
        assertEquals(1, f.log.events.size());
        assertTrue(f.service.isIdle());
    }

    @Test
    void cancelAllCancelsQueuedImmediatelyAndRequestsRunningCancellation() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        AtomicInteger computed = new AtomicInteger();
        AtomicInteger applied = new AtomicInteger();
        AtomicReference<CancelToken> runningToken = new AtomicReference<>();
        AsyncHandle running = f.service.submit(new AsyncRequest<>(
                "cancelall:running", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> {
                    computed.incrementAndGet();
                    runningToken.set(context.cancelToken());
                    return 2;
                },
                result -> applied.incrementAndGet()));
        f.runWorker();
        assertEquals(AsyncState.RUNNING, running.state());
        AsyncHandle queuedOne = f.service.submit(new AsyncRequest<>(
                "cancelall:q1", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> {
                    computed.incrementAndGet();
                    return 1;
                },
                result -> applied.incrementAndGet()));
        AsyncHandle queuedTwo = f.service.submit(new AsyncRequest<>(
                "cancelall:q2", Generation.initial(), 0L, 0L, Budget.unlimited(), "plan",
                context -> {
                    computed.incrementAndGet();
                    return 3;
                },
                result -> applied.incrementAndGet()));
        assertEquals(3, f.service.activeCount());
        assertFalse(runningToken.get().isCancelled());

        f.service.cancelAll();
        assertEquals(AsyncState.CANCELLED, queuedOne.state());
        assertEquals(AsyncCodes.CANCELLED, queuedOne.code());
        assertEquals(AsyncState.CANCELLED, queuedTwo.state());
        assertEquals(AsyncCodes.CANCELLED, queuedTwo.code());
        assertEquals(AsyncState.RUNNING, running.state());
        assertEquals("", running.code());
        assertTrue(runningToken.get().isCancelled());
        assertEquals(1, f.service.activeCount());
        assertEquals(2, f.log.events.size());
        assertEquals("CANCELLED", f.log.events.get(0).fields().get("state"));
        assertEquals("CANCELLED", f.log.events.get(1).fields().get("state"));
        assertFalse(running.cancel());

        f.service.cancelAll();
        assertEquals(1, f.service.activeCount());
        assertEquals(2, f.log.events.size());
        f.main.drain();
        assertEquals(AsyncState.CANCELLED, running.state());
        assertEquals(AsyncCodes.CANCELLED, running.code());
        assertTrue(running.isDone());
        assertEquals(1, computed.get());
        assertEquals(0, applied.get());
        assertEquals(0, f.service.activeCount());
        assertTrue(f.service.isIdle());
        assertEquals(3, f.log.events.size());
        assertEquals("CANCELLED", f.log.events.get(2).fields().get("state"));
        assertEquals(AsyncCodes.CANCELLED, f.log.events.get(2).fields().get("code"));

        assertEquals(2, f.executor.pending());
        f.runWorker();
        f.runWorker();
        assertEquals(1, computed.get());
        assertEquals(0, applied.get());
        assertEquals(3, f.log.events.size());
    }
}
