package com.gtnhrts.rts.test.core.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gtnhrts.rts.core.runtime.TickFailureHandler;
import com.gtnhrts.rts.core.runtime.TickListener;
import com.gtnhrts.rts.core.runtime.TickPipeline;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

final class TickPipelineTest {

    @Test
    void dispatchCallsListenersInRegistrationOrder() {
        List<String> calls = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        TickPipeline pipeline = new TickPipeline((name, tick, failure) ->
                failures.add(name + "@" + tick + ":" + failure.getClass().getSimpleName()));
        pipeline.add(listener("alpha", tick -> calls.add("alpha:" + tick)));
        pipeline.add(listener("beta", tick -> calls.add("beta:" + tick)));
        pipeline.add(listener("gamma", tick -> calls.add("gamma:" + tick)));

        assertEquals(0, pipeline.dispatch(7L));
        assertEquals(List.of("alpha:7", "beta:7", "gamma:7"), calls);
        assertEquals(List.of("alpha", "beta", "gamma"), pipeline.names());
        assertEquals(3, pipeline.size());
        assertTrue(failures.isEmpty());
    }

    @Test
    void failingListenerIsIsolatedReportedAndDoesNotSkipLaterListeners() {
        List<String> calls = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        IllegalStateException boom = new IllegalStateException("b failed");
        TickPipeline pipeline = new TickPipeline((name, tick, failure) ->
                failures.add(name + "@" + tick + ":" + failure.getClass().getSimpleName()));
        pipeline.add(listener("a", tick -> calls.add("a")));
        pipeline.add(listener("b", tick -> {
            calls.add("b");
            throw boom;
        }));
        pipeline.add(listener("c", tick -> calls.add("c")));

        assertEquals(1, pipeline.dispatch(11L));
        assertEquals(List.of("a", "b", "c"), calls);
        assertEquals(List.of("b@11:IllegalStateException"), failures);
    }

    @Test
    void listenerErrorIsIsolatedAsWell() {
        AtomicInteger laterCalls = new AtomicInteger();
        AtomicReference<Throwable> reported = new AtomicReference<>();
        TickPipeline pipeline = new TickPipeline((name, tick, failure) -> reported.set(failure));
        pipeline.add(listener("a", tick -> {
            throw new AssertionError("listener error");
        }));
        pipeline.add(listener("b", tick -> laterCalls.incrementAndGet()));

        assertEquals(1, pipeline.dispatch(3L));
        assertEquals(1, laterCalls.get());
        assertInstanceOf(AssertionError.class, reported.get());
    }

    @Test
    void failingFailureHandlerIsSwallowedAndFailureStillCounted() {
        List<String> calls = new ArrayList<>();
        AtomicInteger handlerCalls = new AtomicInteger();
        TickFailureHandler handler = (name, tick, failure) -> {
            handlerCalls.incrementAndGet();
            throw new RuntimeException("reporter failed");
        };
        TickPipeline pipeline = new TickPipeline(handler);
        pipeline.add(listener("a", tick -> calls.add("a")));
        pipeline.add(listener("b", tick -> {
            calls.add("b");
            throw new IllegalArgumentException("bad tick");
        }));
        pipeline.add(listener("c", tick -> calls.add("c")));

        assertEquals(1, pipeline.dispatch(4L));
        assertEquals(List.of("a", "b", "c"), calls);
        assertEquals(1, handlerCalls.get());
    }

    @Test
    void addingOrRemovingDuringDispatchIsRejected() {
        AtomicReference<Throwable> addFailure = new AtomicReference<>();
        AtomicReference<Throwable> removeFailure = new AtomicReference<>();
        TickPipeline pipeline = new TickPipeline((name, tick, failure) -> { });
        pipeline.add(listener("first", tick -> { }));
        pipeline.add(listener("mutator", tick -> {
            try {
                pipeline.add(listener("late", ignored -> { }));
            } catch (Throwable failure) {
                addFailure.set(failure);
            }
            try {
                pipeline.remove("first");
            } catch (Throwable failure) {
                removeFailure.set(failure);
            }
        }));
        pipeline.add(listener("last", tick -> { }));

        assertEquals(0, pipeline.dispatch(1L));
        assertInstanceOf(IllegalStateException.class, addFailure.get());
        assertInstanceOf(IllegalStateException.class, removeFailure.get());
        assertEquals(List.of("first", "mutator", "last"), pipeline.names());
        assertEquals(3, pipeline.size());
    }

    @Test
    void dispatchIsNotReentrant() {
        AtomicReference<Throwable> reentrant = new AtomicReference<>();
        TickPipeline pipeline = new TickPipeline((name, tick, failure) -> { });
        pipeline.add(listener("outer", tick -> {
            try {
                pipeline.dispatch(tick + 1L);
            } catch (Throwable failure) {
                reentrant.set(failure);
            }
        }));
        assertEquals(0, pipeline.dispatch(0L));
        assertInstanceOf(IllegalStateException.class, reentrant.get());
    }

    @Test
    void duplicateAndInvalidNamesAreRejectedButRemovedNameCanBeReused() {
        TickPipeline pipeline = new TickPipeline((name, tick, failure) -> { });
        TickListener alpha = listener("alpha", tick -> { });
        pipeline.add(alpha);
        assertThrows(IllegalArgumentException.class, () -> pipeline.add(listener("alpha", tick -> { })));
        assertThrows(IllegalArgumentException.class, () -> pipeline.add(listener("", tick -> { })));
        assertThrows(NullPointerException.class, () -> pipeline.add(null));
        assertEquals(1, pipeline.size());
        assertFalse(pipeline.remove("missing"));
        assertTrue(pipeline.remove("alpha"));
        assertEquals(0, pipeline.size());
        assertTrue(pipeline.names().isEmpty());
        pipeline.add(listener("alpha", tick -> { }));
        assertEquals(List.of("alpha"), pipeline.names());
        assertThrows(UnsupportedOperationException.class, () -> pipeline.names().add("x"));
        assertThrows(NullPointerException.class, () -> pipeline.remove(null));
    }

    private static TickListener listener(String name, Consumer<Long> action) {
        return new TickListener() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void onTick(long tick) {
                action.accept(tick);
            }
        };
    }
}
