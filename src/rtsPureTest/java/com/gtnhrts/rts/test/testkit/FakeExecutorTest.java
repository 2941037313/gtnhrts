package com.gtnhrts.rts.test.testkit;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.core.runtime.MainThreadViolation;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
final class FakeExecutorTest {
    @Test void executorsAndMainThreadQueueAreDeterministicAndIsolateFailures() {
        RecordingSink sink = new RecordingSink();
        DirectExecutor direct = new DirectExecutor(sink);
        List<String> ran = new ArrayList<>();
        direct.execute("ok", () -> ran.add("ok"));
        direct.execute("fail", () -> { throw new RuntimeException("boom"); });
        direct.execute(() -> ran.add("after"));
        assertEquals(List.of("ok", "after"), ran);
        assertEquals(List.of("ok", "fail", "task"), direct.labels());
        assertEquals(1, direct.failures().size());
        assertTrue(direct.failures().get(0) instanceof RuntimeException);
        assertEquals(1, sink.count("RTS-RUN-004"));
        assertEquals("fail", sink.events().get(0).operationId());
        direct.execute("error", () -> { throw new AssertionError("error"); });
        assertEquals(2, direct.failures().size());
        assertThrows(NullPointerException.class, () -> direct.execute("x", null));
        assertThrows(IllegalArgumentException.class, () -> direct.execute(" ", () -> {}));
        direct.shutdown(); direct.shutdown();
        assertThrows(IllegalStateException.class, () -> direct.execute("late", () -> {}));

        FakeExecutor queued = new FakeExecutor(sink);
        List<String> trace = new ArrayList<>();
        queued.execute("one", () -> trace.add("one"));
        queued.execute("two", () -> { trace.add("two"); throw new IllegalStateException("bad"); });
        queued.execute("three", () -> trace.add("three"));
        assertEquals(3, queued.pending());
        assertTrue(trace.isEmpty());
        assertTrue(queued.runNext());
        assertEquals(List.of("one"), trace);
        assertEquals(2, queued.runAll());
        assertEquals(List.of("one", "two", "three"), trace);
        assertEquals(List.of("one", "two", "three"), queued.labels());
        assertEquals(1, queued.failures().size());
        assertEquals(3, sink.count("RTS-RUN-004"));
        assertFalse(queued.runNext());
        queued.shutdown(); queued.shutdown();
        assertThrows(IllegalStateException.class, () -> queued.execute("late", () -> {}));

        RecordingSink mainSink = new RecordingSink();
        FakeMainThread main = new FakeMainThread(false, mainSink);
        assertFalse(main.isMainThread());
        MainThreadViolation violation = assertThrows(MainThreadViolation.class, () -> main.assertMainThread("ui"));
        assertEquals("RTS-RUN-001", violation.code());
        List<String> onMain = new ArrayList<>();
        main.execute(() -> { assertTrue(main.isMainThread()); onMain.add("first"); });
        main.execute(() -> { assertTrue(main.isMainThread()); onMain.add("fail"); throw new RuntimeException("boom"); });
        main.execute(() -> { assertTrue(main.isMainThread()); onMain.add("last"); });
        assertEquals(3, main.pending());
        assertTrue(onMain.isEmpty());
        assertEquals(3, main.runPending());
        assertEquals(List.of("first", "fail", "last"), onMain);
        assertFalse(main.isMainThread());
        assertEquals(1, main.failures().size());
        assertEquals(1, mainSink.count("RTS-RUN-004"));
        main.setMainThread(true);
        assertDoesNotThrow(() -> main.assertMainThread("render"));
        main.setMainThread(false);
        assertThrows(MainThreadViolation.class, () -> main.assertMainThread("render"));
    }
}
