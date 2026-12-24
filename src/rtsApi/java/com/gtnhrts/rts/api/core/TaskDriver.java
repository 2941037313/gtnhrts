package com.gtnhrts.rts.api.core;

public interface TaskDriver {

    TaskKind kind();

    void onStart(TaskContext c);

    void onTick(TaskContext c);

    void onInstructionResult(TaskContext c, InstructionResult r);

    void onPause(TaskContext c);

    void onResume(TaskContext c);

    void onCancel(TaskContext c);

    void onRecover(TaskContext c, RecoveryReport report);
}
