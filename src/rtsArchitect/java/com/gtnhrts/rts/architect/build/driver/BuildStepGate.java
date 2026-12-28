package com.gtnhrts.rts.architect.build.driver;

import com.gtnhrts.rts.api.build.BuildStep;
import com.gtnhrts.rts.api.build.BuildWorldView;
import com.gtnhrts.rts.api.build.PlacementCell;
import com.gtnhrts.rts.api.build.ProjectionStatus;
import com.gtnhrts.rts.archcore.build.plan.BuildStage;
import com.gtnhrts.rts.archcore.build.plan.WorkOrder;
import com.gtnhrts.rts.archcore.projection.ProjectionCell;
import com.gtnhrts.rts.archcore.projection.ProjectionModel;
import com.gtnhrts.rts.archcore.projection.ProjectionReason;
import com.gtnhrts.rts.archcore.projection.ProjectionRules;
import java.util.Objects;

/** Pure pre-dispatch gate over the latest projection and read-only world view. */
public final class BuildStepGate {
    public record Decision(boolean allowed, boolean waitRequired, String code, String detail) {
        public Decision {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(detail, "detail");
        }
    }

    public Decision evaluate(WorkOrder order, BuildStage stage, BuildStep step, ProjectionModel model,
            BuildWorldView world, long tick) {
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(world, "world");
        if (order.stale()) return deny("RTS-BLD-035", "order-stale");
        if (model == null || model.stale()) return deny("RTS-BLD-035", "projection-stale");
        if (model.dimension() != order.dimension()) return deny("RTS-BLD-015", "dimension-mismatch");
        if (model.worldRevision() != order.worldRevision() || world.revision() != order.worldRevision())
            return deny("RTS-BLD-035", "revision-mismatch");
        if (!model.planId().equals(order.planId()) || !model.planHash().equals(order.planHash()))
            return deny("RTS-BLD-035", "plan-identity-mismatch");
        boolean unloaded = false;
        for (PlacementCell cell : step.cells()) {
            ProjectionCell pc = model.cells().get(cell.target());
            if (pc == null) return deny("RTS-BLD-035", "projection-cell-missing");
            if (pc.status() == ProjectionStatus.BLOCKED || pc.status() == ProjectionStatus.OUT_OF_RANGE) {
                String code = blockedCode(pc);
                if (pc.reason() == ProjectionReason.CHUNK_UNLOADED) {
                    unloaded = true;
                    continue;
                }
                return deny(code, pc.detail().isEmpty() ? "projection-blocked" : pc.detail());
            }
            if (pc.status() == ProjectionStatus.CONFIG_MISMATCH)
                return deny("RTS-BLD-019", pc.detail().isEmpty() ? "config-mismatch" : pc.detail());
            if (!world.chunkLoaded(cell.target())) {
                unloaded = true;
                continue;
            }
            if (world.revision() != order.worldRevision()) return deny("RTS-BLD-035", "world-revision-changed");
        }
        if (unloaded) return new Decision(false, true, "RTS-BLD-016", "chunk-unloaded");
        return new Decision(true, false, "", "ready");
    }

    private static Decision deny(String code, String detail) {
        return new Decision(false, false, code, detail);
    }

    private static String blockedCode(ProjectionCell cell) {
        if (cell.code() != null && !cell.code().isEmpty()) return cell.code();
        if (cell.reason() == ProjectionReason.OUT_OF_RANGE) return ProjectionRules.CODE_BUILD_BLOCKED;
        String code = ProjectionRules.codeFor(cell.reason());
        return code.isEmpty() ? ProjectionRules.CODE_BUILD_BLOCKED : code;
    }
}
