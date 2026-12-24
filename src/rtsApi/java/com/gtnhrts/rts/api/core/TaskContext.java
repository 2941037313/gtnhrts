package com.gtnhrts.rts.api.core;

public interface TaskContext {

    TaskId taskId();

    TaskSpec spec();

    TaskView view();

    long tick();

    RtsServices services();

    InstructionId newInstructionId();

    boolean requestInstruction(Instruction instruction);

    void reportProgress(TaskProgress p);

    void await(String reasonKey, long wakeAtTick);

    void wake();

    void complete();

    void fail(TaskFailure f);
}
