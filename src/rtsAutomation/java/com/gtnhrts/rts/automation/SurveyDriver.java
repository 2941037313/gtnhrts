package com.gtnhrts.rts.automation;

import com.gtnhrts.rts.api.core.InstructionResult;
import com.gtnhrts.rts.api.core.RecoveryReport;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.api.core.TaskDriver;
import com.gtnhrts.rts.api.core.TaskFailure;
import com.gtnhrts.rts.api.core.TaskKind;
import com.gtnhrts.rts.api.world.ViewScope;
import com.gtnhrts.rts.api.world.WorldQuery;
import com.gtnhrts.rts.automation.world.WorldReadSource;
import java.util.Map;

/** One bounded, read-only observation centered on the local player. No instruction or input is sent. */
record SurveyDriver(WorldReadSource source, WorldQuery world, AutomationRuntime runtime) implements TaskDriver {
    static final TaskKind KIND = TaskKind.of("automation.survey");
    @Override public TaskKind kind() { return KIND; }
    @Override public void onTick(TaskContext c) {
        var player = source.readPlayer();
        if (player.isEmpty()) {
            c.fail(new TaskFailure("RTS-INT-007", "rts.core.command.not_ready", Map.of(), true));
            return;
        }
        var area = new ViewScope(source.dimension(), player.get().feet(), 2);
        runtime.observed(area, world.snapshot(area));
        c.complete();
    }
    @Override public void onStart(TaskContext c) { }
    @Override public void onPause(TaskContext c) { }
    @Override public void onResume(TaskContext c) { }
    @Override public void onCancel(TaskContext c) { }
    @Override public void onRecover(TaskContext c, RecoveryReport report) { }
    @Override public void onInstructionResult(TaskContext c, InstructionResult result) {
        throw new IllegalStateException("survey never issues instructions");
    }
}
