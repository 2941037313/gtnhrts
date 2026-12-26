package com.gtnhrts.rts.archcore.build.plan;

import com.gtnhrts.rts.api.build.BuildPlan;
import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.projection.ProjectionRules;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Pure deterministic work-order planner; no world/stock/task/ledger side effects. */
public final class WorkOrderPlanner {
    private static final Comparator<WorkOrderIssue> ISSUE_ORDER = Comparator.comparing(WorkOrderIssue::code)
            .thenComparingInt(WorkOrderIssue::stageIndex)
            .thenComparing((WorkOrderIssue issue) -> issue.target()
                    .map(p -> p.x() + "," + p.y() + "," + p.z()).orElse(""))
            .thenComparing(WorkOrderIssue::detail);

    public WorkOrder plan(String orderId, TaskId taskId, WorkOrderRequest request) {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(request, "request");
        BuildPlan plan = request.plan();
        StageSplitter.Result split = new StageSplitter().analyze(request);
        MaterialGapPlan material;
        if (split.stale()) {
            material = new MaterialGapPlan(request.projection().materialKnown(), request.projection().required(), request.projection().available(),
                    request.projection().missing(), List.of(), List.of());
        } else {
            material = new MaterialGapPlanner().compute(request, split.stages());
        }
        List<WorkOrderIssue> issues = new ArrayList<>(split.issues());
        if (!material.known()) {
            issues.add(new WorkOrderIssue(ProjectionRules.CODE_MATERIAL_SHORTAGE, -1,
                    java.util.Optional.empty(), "stock-unknown"));
        }
        issues.sort(ISSUE_ORDER);
        List<WorkOrderIssue> unique = new ArrayList<>();
        for (WorkOrderIssue issue : issues)
            if (unique.isEmpty() || !unique.get(unique.size() - 1).equals(issue)) unique.add(issue);
        List<BuildStage> stages = split.stale() ? List.of() : split.stages();
        WorkOrder draft = new WorkOrder(orderId, taskId, plan.sourceHash(), plan.sourceHash(), plan.planId(),
                plan.planHash(), "pending", plan.dimension(), plan.anchorCell(), plan.worldRevision(),
                request.observedAtTick(), stages, split.deferredSteps(), material.required(), material.available(),
                material.missing(), material.known(), material.gaps(), material.productionNeeds(), unique,
                request.structures(), split.stale());
        String hash = WorkOrderHash.orderHash(draft);
        return new WorkOrder(draft.orderId(), draft.taskId(), draft.blueprintId(), draft.sourceHash(),
                draft.planId(), draft.planHash(), hash, draft.dimension(), draft.anchorCell(), draft.worldRevision(),
                draft.observedAtTick(), draft.stages(), draft.deferredSteps(), draft.required(), draft.available(),
                draft.missing(), draft.materialKnown(), draft.gaps(), draft.productionNeeds(), draft.issues(),
                draft.structures(), draft.stale());
    }
}
