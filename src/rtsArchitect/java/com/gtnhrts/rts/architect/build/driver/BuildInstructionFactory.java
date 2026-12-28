package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.core.Instruction;
import com.gtnhrts.rts.api.core.InstructionPolicy;
import com.gtnhrts.rts.api.core.TaskContext;
import com.gtnhrts.rts.archcore.build.plan.BuildStage;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import java.util.Objects;

/** Creates the single frozen instruction shape for a build step; never executes it. */
public final class BuildInstructionFactory {
    public Instruction create(TaskContext ctx, WorkOrder order, BuildStage stage, BuildStep step) {
        Objects.requireNonNull(ctx, "ctx");
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(step, "step");
        String kind = BuildInstructionKinds.of(step.kind());
        BuildInstructionArgs args = new BuildInstructionArgs(order.orderId(), order.planId(), order.planHash(),
                stage.index(), step.index(), step.kind().name(), order.worldRevision(),
                BuildInstructionArgs.cellsDigest(step));
        return new Instruction(ctx.newInstructionId(), ctx.taskId(), kind, args.toMap(),
                InstructionPolicy.world(BuildDriverPolicy.timeoutTicks(step), false));
    }
}
