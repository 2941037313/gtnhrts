package com.gtnhrts.rts.api.core;

public interface InstructionContext {

    InstructionId instructionId();

    TaskId taskId();

    long tick();

    boolean cancelRequested();

    RtsServices services();

    void reportProgress(InstructionProgress p);

    <T> T state(Class<T> type);

    void state(Object value);
}
