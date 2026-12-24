package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.TaskId;

/** Scheduler admission authority used by P018 bound TaskContext instances. */
@FunctionalInterface
public interface InstructionAdmission {
    AdmissionResult request(TaskId taskId, long taskRevision, Instruction instruction, long tick);
}
