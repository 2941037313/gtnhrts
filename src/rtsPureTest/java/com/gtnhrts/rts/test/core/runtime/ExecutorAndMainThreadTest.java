package com.gtnhrts.rts.test.core.runtime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.runtime.Executor;
import com.gtnhrts.rts.core.runtime.MainThread;
import com.gtnhrts.rts.core.runtime.MainThreadViolation;
import com.gtnhrts.rts.core.runtime.RuntimeCodes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class ExecutorAndMainThreadTest {

    @Test
    void executorIsolatesTaskFailureAndContinuesToAcceptWork() {
        InlineExecutor executor = new InlineExecutor();
        RuntimeException boom = new RuntimeException("task failed");
        assertDoesNotThrow(() -> executor.execute(() -> {
            throw boom;
        }));
        assertEquals(1, executor.failures.size());
        assertSame(boom, executor.failures.get(0));
        assertEquals(List.of("task"), executor.labels);

        AtomicInteger ran = new AtomicInteger();
        assertDoesNotThrow(() -> executor.execute("after-failure", ran::incrementAndGet));
        assertEquals(1, ran.get());
        assertEquals(List.of("task", "after-failure"), executor.labels);
    }

    @Test
    void executorRejectsEmptyLabelAndNullTask() {
        InlineExecutor executor = new InlineExecutor();
        assertThrows(IllegalArgumentException.class, () -> executor.execute("", () -> { }));
        assertThrows(NullPointerException.class, () -> executor.execute("label", null));
        assertThrows(NullPointerException.class, () -> executor.execute(null));
        assertTrue(executor.labels.isEmpty());
        assertTrue(executor.failures.isEmpty());
    }

    @Test
    void executorShutdownIsIdempotentAndRejectsNewWork() {
        InlineExecutor executor = new InlineExecutor();
        executor.shutdown();
        executor.shutdown();
        IllegalStateException rejected = assertThrows(IllegalStateException.class,
                () -> executor.execute("late", () -> { }));
        assertEquals(RuntimeCodes.EXECUTOR_REJECTED, rejected.getMessage());
        assertTrue(executor.shutdown);
    }

    @Test
    void mainThreadAssertionThrowsViolationOffMainThread() {
        FakeMainThread offMain = new FakeMainThread(false);
        assertFalse(offMain.isMainThread());
        MainThreadViolation violation = assertThrows(MainThreadViolation.class,
                () -> offMain.assertMainThread("x"));
        assertEquals(RuntimeCodes.MAIN_THREAD_VIOLATION, violation.code());
        assertEquals("x", violation.operation());
        assertEquals(Thread.currentThread().getName(), violation.threadName());
        assertEquals("RTS-RUN-001 MAIN_THREAD_VIOLATION x @ " + Thread.currentThread().getName(),
                violation.getMessage());
        assertTrue(violation instanceof IllegalStateException);
    }

    @Test
    void mainThreadAssertionPassesOnMainThreadAndViolationRecordsFields() {
        FakeMainThread onMain = new FakeMainThread(true);
        assertDoesNotThrow(() -> onMain.assertMainThread("ok"));
        MainThreadViolation violation = new MainThreadViolation("render", "worker-7");
        assertEquals("RTS-RUN-001", violation.code());
        assertEquals("render", violation.operation());
        assertEquals("worker-7", violation.threadName());
        assertEquals("RTS-RUN-001 MAIN_THREAD_VIOLATION render @ worker-7", violation.getMessage());
        assertEquals("RTS-RUN-001", new MainThreadViolation("save").code());
    }

    @Test
    void mainThreadExecuteDefersWorkUntilDispatchedOnMainThread() {
        FakeMainThread offMain = new FakeMainThread(false);
        AtomicInteger runs = new AtomicInteger();
        offMain.execute(runs::incrementAndGet);
        offMain.execute(() -> {
            throw new IllegalStateException("isolated");
        });
        assertEquals(0, runs.get(), "queued tasks must not run inline on the caller");
        offMain.drain();
        assertEquals(1, runs.get());
        assertEquals(1, offMain.failures.size());
        assertEquals(0, offMain.pending());
    }

    private static final class InlineExecutor implements Executor {
        private boolean shutdown;
        private final List<String> labels = new ArrayList<>();
        private final List<Throwable> failures = new ArrayList<>();

        @Override
        public void execute(String label, Runnable task) {
            if (label == null || label.isEmpty()) {
                throw new IllegalArgumentException("label must not be empty");
            }
            Objects.requireNonNull(task, "task");
            if (shutdown) {
                throw new IllegalStateException(RuntimeCodes.EXECUTOR_REJECTED);
            }
            labels.add(label);
            try {
                task.run();
            } catch (Throwable failure) {
                if (failure instanceof ThreadDeath) {
                    throw (ThreadDeath) failure;
                }
                failures.add(failure);
            }
        }

        @Override
        public void shutdown() {
            shutdown = true;
        }
    }

    private static final class FakeMainThread implements MainThread {
        private final boolean main;
        private final Deque<Runnable> queue = new ArrayDeque<>();
        private final List<Throwable> failures = new ArrayList<>();

        FakeMainThread(boolean main) {
            this.main = main;
        }

        @Override
        public boolean isMainThread() {
            return main;
        }

        @Override
        public void execute(Runnable task) {
            Objects.requireNonNull(task, "task");
            queue.addLast(task);
        }

        void drain() {
            while (!queue.isEmpty()) {
                try {
                    queue.removeFirst().run();
                } catch (Throwable failure) {
                    if (failure instanceof ThreadDeath) {
                        throw (ThreadDeath) failure;
                    }
                    failures.add(failure);
                }
            }
        }

        int pending() {
            return queue.size();
        }
    }
}
