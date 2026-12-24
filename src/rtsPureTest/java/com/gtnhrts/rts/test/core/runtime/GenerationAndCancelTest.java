package com.gtnhrts.rts.test.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.core.runtime.CancelSource;
import com.gtnhrts.rts.core.runtime.Generation;
import com.gtnhrts.rts.core.runtime.GenerationSource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

final class GenerationAndCancelTest {

    @Test
    void generationIsAnImmutableNonNegativeValue() {
        Generation initial = Generation.initial();
        assertEquals(0L, initial.value());
        assertEquals(Generation.of(0L), initial);
        assertEquals(Generation.of(0L).hashCode(), initial.hashCode());
        assertEquals(7L, Generation.of(7L).value());
        assertNotEquals(Generation.of(1L), Generation.of(2L));
        assertThrows(IllegalArgumentException.class, () -> Generation.of(-1L));
        assertEquals(1L, initial.next().value());
    }

    @Test
    void generationNextFailsAtLongMaxValueWithoutWrapping() {
        Generation max = Generation.of(Long.MAX_VALUE);
        assertThrows(IllegalStateException.class, max::next);
        assertEquals(Long.MAX_VALUE, max.value());
    }

    @Test
    void generationOrderingAndMatching() {
        Generation older = Generation.of(3L);
        Generation newer = older.next();
        assertTrue(newer.isNewerThan(older));
        assertFalse(older.isNewerThan(newer));
        assertFalse(newer.isNewerThan(newer));
        assertTrue(older.matches(Generation.of(3L)));
        assertFalse(older.matches(newer));
    }

    @Test
    void generationSourceAdvancesMonotonicallyAndChecksCurrent() {
        GenerationSource source = new GenerationSource();
        Generation first = source.current();
        assertEquals(Generation.initial(), first);
        assertTrue(source.isCurrent(first));
        Generation second = source.advance();
        assertEquals(Generation.of(1L), second);
        assertFalse(source.isCurrent(first));
        assertTrue(source.isCurrent(second));
        assertTrue(second.isNewerThan(first));
        assertFalse(source.isCurrent(second.next()));
        assertThrows(NullPointerException.class, () -> source.isCurrent(null));
        assertEquals(Generation.of(1L), source.current());
    }

    @Test
    void concurrentAdvancesProduceEveryGenerationExactlyOnce() throws InterruptedException {
        int threads = 4;
        int perThread = 400;
        int total = threads * perThread;
        GenerationSource source = new GenerationSource();
        ConcurrentLinkedQueue<Long> issued = new ConcurrentLinkedQueue<>();
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            Thread worker = new Thread(() -> {
                try {
                    start.await();
                    for (int n = 0; n < perThread; n++) {
                        issued.add(source.advance().value());
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            }, "p012-generation-" + i);
            worker.setDaemon(true);
            workers.add(worker);
            worker.start();
        }
        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS), "generation workers finished in bounded time");
        for (Thread worker : workers) {
            worker.join(1000L);
            assertFalse(worker.isAlive());
        }
        assertEquals(total, issued.size());
        Set<Long> distinct = new HashSet<>(issued);
        assertEquals(total, distinct.size());
        for (long value = 1L; value <= total; value++) {
            assertTrue(distinct.contains(value));
        }
        assertEquals(Generation.of(total), source.current());
        assertFalse(source.isCurrent(Generation.of(total - 1L)));
    }

    @Test
    void cancelSourceReturnsStableTokenAndIsIdempotent() {
        CancelSource source = new CancelSource();
        CancelToken token = source.token();
        assertSame(token, source.token());
        assertSame(source, token);
        assertFalse(source.isCancelled());
        assertFalse(token.isCancelled());
        CancelToken none = CancelToken.none();
        assertFalse(none.isCancelled());
        source.cancel();
        source.cancel();
        assertTrue(source.isCancelled());
        assertTrue(token.isCancelled());
        assertFalse(none.isCancelled());
    }

    @Test
    void backgroundPollingObservesCancellationWithoutBlockingCanceller() throws InterruptedException {
        CancelSource source = new CancelSource();
        CancelToken token = source.token();
        CountDownLatch polling = new CountDownLatch(1);
        CountDownLatch observed = new CountDownLatch(1);
        Thread poller = new Thread(() -> {
            polling.countDown();
            while (!token.isCancelled()) {
                Thread.onSpinWait();
            }
            observed.countDown();
        }, "p012-cancel-poller");
        poller.setDaemon(true);
        poller.start();
        assertTrue(polling.await(5, TimeUnit.SECONDS));
        source.cancel();
        assertTrue(observed.await(5, TimeUnit.SECONDS), "poller observed cancellation");
        poller.join(1000L);
        assertFalse(poller.isAlive());
        assertTrue(token.isCancelled());
    }
}
