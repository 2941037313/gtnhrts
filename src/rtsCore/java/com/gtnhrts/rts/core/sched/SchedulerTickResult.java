package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.TaskId;
import java.util.List;
import java.util.Objects;

public record SchedulerTickResult(long tick, List<TaskId> serviced, List<TaskId> deferred,
        List<InstructionId> admitted, List<InstructionResult> delivered, boolean budgetExhausted,
        List<String> codes) {
    public SchedulerTickResult {
        if (tick < 0L) throw new IllegalArgumentException("negative tick");
        serviced = List.copyOf(Objects.requireNonNull(serviced, "serviced"));
        deferred = List.copyOf(Objects.requireNonNull(deferred, "deferred"));
        admitted = List.copyOf(Objects.requireNonNull(admitted, "admitted"));
        delivered = List.copyOf(Objects.requireNonNull(delivered, "delivered"));
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
    }
}
