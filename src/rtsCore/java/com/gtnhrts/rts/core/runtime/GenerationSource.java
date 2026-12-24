package com.gtnhrts.rts.core.runtime;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Thread-safe monotonic generation issuer. */
public final class GenerationSource {

    private final AtomicLong current = new AtomicLong(0L);

    public Generation current() {
        return Generation.of(current.get());
    }

    public Generation advance() {
        while (true) {
            long observed = current.get();
            if (observed == Long.MAX_VALUE) {
                throw new IllegalStateException("GenerationSource cannot advance beyond Long.MAX_VALUE");
            }
            long next = observed + 1L;
            if (current.compareAndSet(observed, next)) {
                return Generation.of(next);
            }
        }
    }

    public boolean isCurrent(Generation expected) {
        Objects.requireNonNull(expected, "expected");
        return expected.value() == current.get();
    }
}
