package com.gtnhrts.rts.test.core.async;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.core.async.AsyncCodes;
import com.gtnhrts.rts.core.async.AsyncHandle;
import com.gtnhrts.rts.core.async.AsyncRequest;
import com.gtnhrts.rts.core.async.AsyncState;
import com.gtnhrts.rts.core.runtime.Budget;
import com.gtnhrts.rts.core.runtime.Generation;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class AsyncIdempotencyTest {

    @Test
    void sameKeySameTripleReturnsExistingHandleAndComputesAppliesEmitsOnce() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(5L);
        f.revision.set(1L);
        AtomicInteger firstCompute = new AtomicInteger();
        AtomicInteger firstApply = new AtomicInteger();
        AtomicInteger otherCompute = new AtomicInteger();
        AtomicInteger otherApply = new AtomicInteger();
        AsyncHandle first = f.service.submit(new AsyncRequest<>(
                "idem:same", Generation.initial(), 5L, 1L, Budget.unlimited(), "first",
                context -> {
                    firstCompute.incrementAndGet();
                    return "value";
                },
                result -> firstApply.incrementAndGet()));

        AsyncHandle duplicateRunning = f.service.submit(new AsyncRequest<>(
                "idem:same", Generation.initial(), 5L, 1L, Budget.unlimited(), "second",
                context -> {
                    otherCompute.incrementAndGet();
                    return "other";
                },
                result -> otherApply.incrementAndGet()));
        assertSame(first, duplicateRunning);
        assertEquals(1, f.service.activeCount());
        assertEquals(1, f.executor.pending());
        assertEquals(1, f.executor.labels.size());
        assertEquals(0, firstCompute.get());
        assertEquals(0, otherCompute.get());

        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.APPLIED, first.state());
        assertEquals("", first.code());
        assertEquals(1, firstCompute.get());
        assertEquals(1, firstApply.get());
        assertEquals(0, otherCompute.get());
        assertEquals(0, otherApply.get());
        assertEquals(1, f.log.events.size());
        assertEquals(first.operationId(), f.log.events.get(0).aggregateId());
        assertEquals("APPLIED", f.log.events.get(0).fields().get("state"));

        AsyncHandle duplicateTerminal = f.service.submit(new AsyncRequest<>(
                "idem:same", Generation.initial(), 5L, 1L, Budget.unlimited(), "third",
                context -> {
                    otherCompute.incrementAndGet();
                    return "other-terminal";
                },
                result -> otherApply.incrementAndGet()));
        assertSame(first, duplicateTerminal);
        assertEquals(AsyncState.APPLIED, duplicateTerminal.state());
        assertEquals(0, f.executor.pending());
        assertEquals(1, firstCompute.get());
        assertEquals(1, firstApply.get());
        assertEquals(0, otherCompute.get());
        assertEquals(0, otherApply.get());
        assertEquals(1, f.log.events.size());
        assertTrue(f.service.isIdle());
    }

    @Test
    void sameKeyNewRevisionWhileQueuedSupersedesOldAndRunsNew() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(5L);
        f.revision.set(1L);
        AtomicInteger oldCompute = new AtomicInteger();
        AtomicInteger oldApply = new AtomicInteger();
        AtomicInteger newCompute = new AtomicInteger();
        AtomicInteger newApply = new AtomicInteger();
        AsyncHandle oldHandle = f.service.submit(new AsyncRequest<>(
                "idem:queued-override", Generation.initial(), 5L, 1L, Budget.unlimited(), "old",
                context -> {
                    oldCompute.incrementAndGet();
                    return "old";
                },
                result -> oldApply.incrementAndGet()));
        assertEquals(AsyncState.QUEUED, oldHandle.state());
        f.revision.set(2L);
        AsyncHandle newHandle = f.service.submit(new AsyncRequest<>(
                "idem:queued-override", Generation.initial(), 5L, 2L, Budget.unlimited(), "new",
                context -> {
                    newCompute.incrementAndGet();
                    return "new";
                },
                result -> newApply.incrementAndGet()));

        assertEquals(AsyncState.DISCARDED, oldHandle.state());
        assertEquals(AsyncCodes.SUPERSEDED, oldHandle.code());
        assertTrue(oldHandle.isDone());
        assertEquals(AsyncState.QUEUED, newHandle.state());
        assertEquals("", newHandle.code());
        assertNotEquals(oldHandle.operationId(), newHandle.operationId());
        assertEquals("async-1", oldHandle.operationId());
        assertEquals("async-2", newHandle.operationId());
        assertEquals(1, f.service.activeCount());
        assertEquals(2, f.executor.pending());
        assertEquals(0, oldCompute.get());
        assertEquals(0, newCompute.get());
        assertEquals(1, f.log.events.size());
        assertEquals(oldHandle.operationId(), f.log.events.get(0).aggregateId());
        assertEquals("DISCARDED", f.log.events.get(0).fields().get("state"));
        assertEquals(AsyncCodes.SUPERSEDED, f.log.events.get(0).fields().get("code"));

        f.runWorker();
        assertEquals(0, oldCompute.get());
        assertEquals(0, oldApply.get());
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.DISCARDED, oldHandle.state());
        assertEquals(AsyncState.APPLIED, newHandle.state());
        assertEquals(1, newCompute.get());
        assertEquals(1, newApply.get());
        assertEquals(0, oldCompute.get());
        assertEquals(0, oldApply.get());
        assertEquals(0, f.service.activeCount());
        assertTrue(f.service.isIdle());
        assertEquals(2, f.log.events.size());
        assertEquals(newHandle.operationId(), f.log.events.get(1).aggregateId());
        assertEquals("APPLIED", f.log.events.get(1).fields().get("state"));
    }

    @Test
    void sameKeyNewRevisionWhileRunningSupersedesAndDiscardsOnFinish() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(5L);
        f.revision.set(1L);
        AtomicInteger oldCompute = new AtomicInteger();
        AtomicInteger oldApply = new AtomicInteger();
        AtomicInteger newCompute = new AtomicInteger();
        AtomicInteger newApply = new AtomicInteger();
        AtomicReference<CancelToken> oldToken = new AtomicReference<>();
        AsyncHandle oldHandle = f.service.submit(new AsyncRequest<>(
                "idem:running-override", Generation.initial(), 5L, 1L, Budget.unlimited(), "old",
                context -> {
                    oldCompute.incrementAndGet();
                    oldToken.set(context.cancelToken());
                    return "old";
                },
                result -> oldApply.incrementAndGet()));
        f.runWorker();
        assertEquals(AsyncState.RUNNING, oldHandle.state());
        assertFalse(oldToken.get().isCancelled());
        assertEquals(1, f.main.pending());

        f.revision.set(2L);
        AsyncHandle newHandle = f.service.submit(new AsyncRequest<>(
                "idem:running-override", Generation.initial(), 5L, 2L, Budget.unlimited(), "new",
                context -> {
                    newCompute.incrementAndGet();
                    return "new";
                },
                result -> newApply.incrementAndGet()));
        assertEquals(AsyncState.RUNNING, oldHandle.state());
        assertEquals("", oldHandle.code());
        assertTrue(oldToken.get().isCancelled());
        assertFalse(oldHandle.cancel());
        assertEquals(AsyncState.QUEUED, newHandle.state());
        assertEquals(2, f.service.activeCount());
        assertEquals(1, f.executor.pending());
        assertTrue(f.log.events.isEmpty());

        f.runWorker();
        assertEquals(AsyncState.RUNNING, newHandle.state());
        assertEquals(2, f.main.pending());
        assertEquals(2, f.service.activeCount());
        f.main.drain();

        assertEquals(AsyncState.DISCARDED, oldHandle.state());
        assertEquals(AsyncCodes.SUPERSEDED, oldHandle.code());
        assertEquals(AsyncState.APPLIED, newHandle.state());
        assertEquals("", newHandle.code());
        assertEquals(1, oldCompute.get());
        assertEquals(0, oldApply.get());
        assertEquals(1, newCompute.get());
        assertEquals(1, newApply.get());
        assertEquals(0, f.service.activeCount());
        assertTrue(f.service.isIdle());
        assertEquals(2, f.log.events.size());
        assertEquals(oldHandle.operationId(), f.log.events.get(0).aggregateId());
        assertEquals("DISCARDED", f.log.events.get(0).fields().get("state"));
        assertEquals(AsyncCodes.SUPERSEDED, f.log.events.get(0).fields().get("code"));
        assertEquals(newHandle.operationId(), f.log.events.get(1).aggregateId());
        assertEquals("APPLIED", f.log.events.get(1).fields().get("state"));
        assertFalse(oldHandle.cancel());
        assertEquals(2, f.log.events.size());
    }

    @Test
    void changedWorldRevisionOrGenerationIsAlsoANewTriple() {
        AsyncTestSupport.Fixture f = new AsyncTestSupport.Fixture(4);
        f.worldRevision.set(10L);
        f.revision.set(1L);
        AtomicInteger oldCompute = new AtomicInteger();
        AtomicInteger oldApply = new AtomicInteger();
        AtomicInteger newApply = new AtomicInteger();

        AsyncHandle oldWorld = f.service.submit(new AsyncRequest<>(
                "idem:world", Generation.initial(), 10L, 1L, Budget.unlimited(), "old-world",
                context -> {
                    oldCompute.incrementAndGet();
                    return "old-world";
                },
                result -> oldApply.incrementAndGet()));
        f.worldRevision.set(11L);
        AsyncHandle newWorld = f.service.submit(new AsyncRequest<>(
                "idem:world", Generation.initial(), 11L, 1L, Budget.unlimited(), "new-world",
                context -> "new-world",
                result -> newApply.incrementAndGet()));
        assertEquals(AsyncState.DISCARDED, oldWorld.state());
        assertEquals(AsyncCodes.SUPERSEDED, oldWorld.code());
        assertEquals(AsyncState.QUEUED, newWorld.state());
        assertNotEquals(oldWorld.operationId(), newWorld.operationId());
        f.runWorker();
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.APPLIED, newWorld.state());
        assertEquals(0, oldCompute.get());
        assertEquals(0, oldApply.get());
        assertEquals(1, newApply.get());
        assertEquals(2, f.log.events.size());

        f.generations.advance();
        AsyncHandle oldGeneration = f.service.submit(new AsyncRequest<>(
                "idem:generation", Generation.of(1L), 11L, 1L, Budget.unlimited(), "old-gen",
                context -> {
                    oldCompute.incrementAndGet();
                    return "old-gen";
                },
                result -> oldApply.incrementAndGet()));
        f.generations.advance();
        AsyncHandle newGeneration = f.service.submit(new AsyncRequest<>(
                "idem:generation", Generation.of(2L), 11L, 1L, Budget.unlimited(), "new-gen",
                context -> "new-gen",
                result -> newApply.incrementAndGet()));
        assertEquals(AsyncState.DISCARDED, oldGeneration.state());
        assertEquals(AsyncCodes.SUPERSEDED, oldGeneration.code());
        assertEquals(AsyncState.QUEUED, newGeneration.state());
        f.runWorker();
        f.runWorker();
        f.main.drain();
        assertEquals(AsyncState.APPLIED, newGeneration.state());
        assertEquals(0, oldCompute.get());
        assertEquals(0, oldApply.get());
        assertEquals(2, newApply.get());
        assertEquals(4, f.log.events.size());
        assertEquals("DISCARDED", f.log.events.get(2).fields().get("state"));
        assertEquals(AsyncCodes.SUPERSEDED, f.log.events.get(2).fields().get("code"));
        assertEquals("APPLIED", f.log.events.get(3).fields().get("state"));
        assertTrue(f.service.isIdle());
    }
}
