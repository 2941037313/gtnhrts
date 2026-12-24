package com.gtnhrts.rts.test.core.task.testkit;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.core.task.model.TaskIdSource;
import java.util.UUID;

/** Deterministic sequential UUID source for task creation tests. */
public final class SequenceTaskIds implements TaskIdSource {

    private long sequence;

    public SequenceTaskIds() {
        this(1L);
    }

    public SequenceTaskIds(long first) {
        this.sequence = first;
    }

    @Override
    public TaskId next() {
        long value = sequence++;
        return TaskId.of(new UUID(0L, value));
    }

    public long issued() {
        return sequence - 1L;
    }
}
