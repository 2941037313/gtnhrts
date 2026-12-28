package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.archcore.build.plan.BuildTaskKinds;
import java.util.Objects;

/** C01 TaskDriver for architect.build; all decisions are delegated to the instance engine. */
public final class BuildTaskDriver implements TaskDriver {
    private final BuildDriverEngine engine;
    public BuildTaskDriver(BuildDriverEngine engine) { this.engine = Objects.requireNonNull(engine, "engine"); }
    @Override public TaskKind kind() { return BuildTaskKinds.BUILD; }
    @Override public void onStart(TaskContext c) { engine.onStart(c); }
    @Override public void onTick(TaskContext c) { engine.onTick(c); }
    @Override public void onInstructionResult(TaskContext c, InstructionResult r) { engine.onInstructionResult(c, r); }
    @Override public void onPause(TaskContext c) { engine.onPause(c); }
    @Override public void onResume(TaskContext c) { engine.onResume(c); }
    @Override public void onCancel(TaskContext c) { engine.onCancel(c); }
    @Override public void onRecover(TaskContext c, RecoveryReport report) { engine.onRecover(c, report); }
}
