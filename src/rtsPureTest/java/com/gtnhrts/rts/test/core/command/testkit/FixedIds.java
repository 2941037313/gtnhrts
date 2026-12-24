package com.gtnhrts.rts.test.core.command.testkit;

import com.gtnhrts.rts.api.core.CommandId;
import java.util.UUID;
import java.util.function.Supplier;

/** Deterministic CommandId sequence for pure tests and bridge adapters. */
public final class FixedIds implements Supplier<CommandId> {

    private long next;

    public FixedIds() {
        this(0L);
    }

    public FixedIds(long start) {
        this.next = start;
    }

    @Override
    public CommandId get() {
        return new CommandId(new UUID(0x1500000000000000L, next++));
    }

    public CommandId next() {
        return get();
    }
}
