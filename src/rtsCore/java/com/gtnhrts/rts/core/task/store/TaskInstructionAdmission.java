package com.gtnhrts.rts.core.task.store;

import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.TaskId;

/**
 * Scheduler-owned admission callback used by TaskRuntime.bindContext. P018 supplies the
 * task identity, current persisted revision and bound tick; the adapter delegates to its
 * single-instruction gate and returns whether the instruction was admitted.
 */
@FunctionalInterface
public interface TaskInstructionAdmission {

    boolean request(TaskId taskId, long taskRevision, Instruction instruction, long tick);
}
