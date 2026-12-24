package com.gtnhrts.rts.test.core.task.testkit;

import com.gtnhrts.rts.api.core.InstructionId;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.core.TaskProgress;
import com.gtnhrts.rts.api.core.TaskSpec;
import com.gtnhrts.rts.api.core.TaskView;
import com.gtnhrts.rts.api.data.ScopeId;
import com.gtnhrts.rts.core.task.store.TaskServiceImpl;
import com.gtnhrts.rts.test.testkit.FakeClock;
import com.gtnhrts.rts.test.testkit.FakeMainThread;
import java.util.Map;
import java.util.UUID;

/** Shared deterministic fixtures and harness for P018 pure tests. */
public final class TaskFixtures {

    public static final TaskKind KIND_A = TaskKind.of("rts.test.work");
    public static final TaskKind KIND_B = TaskKind.of("rts.test.other");
    public static final ScopeId PLAYER = ScopeId.solo("task-model-test")
            .player(UUID.fromString("00000000-0000-0000-0000-0000000000aa"));

    private TaskFixtures() {
    }

    public static final class Harness {
        public final FakeTaskStore store = new FakeTaskStore();
        public final ManualTicker ticker = new ManualTicker();
        public final RecordingSink sink = new RecordingSink();
        public final SequenceTaskIds ids = new SequenceTaskIds();
        public final FakeClock clock = new FakeClock(1_700_000_000_000L);
        public final FakeMainThread mainThread;
        public final TaskServiceImpl service;

        Harness() {
            mainThread = new FakeMainThread(true, sink);
            service = new TaskServiceImpl(PLAYER, store, ticker, mainThread, clock, sink, ids);
            service.registerDriver(noopDriver(KIND_A));
            service.registerDriver(noopDriver(KIND_B));
        }
    }

    public static Harness harness() {
        return new Harness();
    }

    public static TaskSpec spec(TaskKind kind, String title, TaskId parentId, Map<String, String> params) {
        return new TaskSpec(kind, title, parentId, params);
    }

    public static TaskSpec rootSpec(TaskKind kind) {
        return new TaskSpec(kind, "rts.core.task.test", null, Map.of());
    }

    public static TaskSpec childSpec(TaskKind kind, TaskId parentId) {
        return new TaskSpec(kind, "rts.core.task.test.child", parentId, Map.of());
    }

    public static TaskSpec childSpec(TaskKind kind, TaskView parent) {
        return childSpec(kind, parent.id());
    }

    public static TaskDriver noopDriver(TaskKind kind) {
        return new TaskDriver() {
            @Override public TaskKind kind() { return kind; }
            @Override public void onStart(com.gtnhrts.rts.api.core.TaskContext c) { throw new AssertionError("driver callback forbidden"); }
            @Override public void onTick(com.gtnhrts.rts.api.core.TaskContext c) { throw new AssertionError("driver callback forbidden"); }
            @Override public void onInstructionResult(com.gtnhrts.rts.api.core.TaskContext c, com.gtnhrts.rts.api.core.InstructionResult r) { throw new AssertionError("driver callback forbidden"); }
            @Override public void onPause(com.gtnhrts.rts.api.core.TaskContext c) { throw new AssertionError("driver callback forbidden"); }
            @Override public void onResume(com.gtnhrts.rts.api.core.TaskContext c) { throw new AssertionError("driver callback forbidden"); }
            @Override public void onCancel(com.gtnhrts.rts.api.core.TaskContext c) { throw new AssertionError("driver callback forbidden"); }
            @Override public void onRecover(com.gtnhrts.rts.api.core.TaskContext c, com.gtnhrts.rts.api.core.RecoveryReport r) { throw new AssertionError("driver callback forbidden"); }
        };
    }

    public static TaskFailure failure(String code) {
        return new TaskFailure(code, "rts.core.task.recovery-failed", Map.of(), false);
    }

    public static TaskProgress progress(int done, int total) {
        return new TaskProgress(done, total, "rts.core.task.test.progress");
    }

    public static InstructionId instruction(long value) {
        return InstructionId.of(new UUID(0L, value));
    }
}
