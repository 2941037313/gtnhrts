package com.gtnhrts.rts.core.sched;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskGroup;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskView;
import java.util.List;
import java.util.Optional;

/** Adapter seam implemented by P021's TaskRuntimeScheduleAdapter over P018 raw primitives. */
public interface TaskSchedulePort {
    Optional<TaskView> find(TaskId id);
    List<TaskView> snapshots();
    TaskGroup rootGroup();
    TaskGroup group(TaskId parentId);
    TaskDriver driverFor(TaskKind kind);
    TaskContext bindContext(TaskId id, long tick, InstructionAdmission admission);
    Optional<WaitInfo> waitInfo(TaskId id);
    boolean markRunning(TaskId id, long expectedRevision);
    boolean markWaitingWoken(TaskId id, long expectedRevision);
    boolean markPaused(TaskId id, long expectedRevision);
    boolean markNeedsAttention(TaskId id, long expectedRevision, TaskFailure failure);
    boolean markRecovering(TaskId id, long expectedRevision);
    void deliverRecover(TaskId id, RecoveryReport report);

    /** Optional adapter hook after a terminal instruction result was delivered/discarded. */
    default void onInstructionTerminal(TaskId taskId, InstructionId instructionId) { }

    record WaitInfo(long wakeAtTick, String reasonKey, boolean woken) {
        public WaitInfo {
            if (wakeAtTick < 0L || reasonKey == null || reasonKey.isBlank()) {
                throw new IllegalArgumentException("invalid wait info");
            }
        }
    }
}
