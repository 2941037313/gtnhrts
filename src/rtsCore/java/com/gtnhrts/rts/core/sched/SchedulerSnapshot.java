package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.nav.ControlOwner;
import java.util.List;
import java.util.Objects;

public record SchedulerSnapshot(long tick, long worldRevision, ControlOwner controlOwner,
        TaskId leaseTaskId, TaskId activeTaskId, boolean gateBusy, InstructionId gateInstructionId,
        List<TaskId> serviceOrder, List<String> codes) {
    public SchedulerSnapshot {
        if (tick < 0L || worldRevision < 0L) throw new IllegalArgumentException("negative snapshot tick");
        Objects.requireNonNull(controlOwner, "controlOwner");
        serviceOrder = List.copyOf(Objects.requireNonNull(serviceOrder, "serviceOrder"));
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
    }
}
