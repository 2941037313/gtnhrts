package com.rtsforeman.legacy.task.adapters.rts;

import com.google.gson.JsonObject;
import com.rtsforeman.legacy.building.maintenance.MultiblockMaintenanceAction;
import com.rtsforeman.legacy.building.projection.DemolitionManager;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.production.execution.ProductionJob;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.execution.TaskReport;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.world.BlockPos3;

/**
 * RTS 运行时遥测（只读）：当前在跑的东西是什么、跑到哪一步。
 *
 * <p>与 {@link RtsBuildOrderSource} 等「域快照」互补：域快照说工单/任务的状态，这里说
 * RTS 执行器此刻正在做什么（合成 job 的步骤 / 阶段 / 在跑机器，玩家的 TaskReport，
 * 当前放置投影、拆除目标、维护动作）。所有字段只读，不改任何状态。</p>
 */
public final class RtsRuntimeTelemetry {
    private RtsRuntimeTelemetry() {}

    public static JsonObject snapshot() {
        TaskManager tm = TaskManager.get();
        JsonObject out = new JsonObject();
        out.add("taskReport", report(tm));
        out.add("activeJob", job(tm.getActiveJob()));
        out.add("activeProjection", projection(tm.getActiveProjection()));
        out.add("activeDemolition", demolition(tm.getActiveDemolition()));
        out.add("activeMaintenance", maintenance(tm.getActiveMaintenanceAction()));
        out.addProperty("queueRunning", tm.isRunningQueue());
        out.addProperty("hasPausedOrSuspendedJob", tm.hasPausedOrSuspendedJob());
        out.addProperty("hasRecoverableJob", tm.hasRecoverableJob());
        if (tm.hasRecoverableJob()) out.addProperty("recoverySummary", safe(tm.getRecoverySummary()));
        return out;
    }

    private static JsonObject report(TaskManager tm) {
        try {
            TaskReport r = tm.taskReport();
            if (r == null) return null;
            JsonObject j = new JsonObject();
            j.addProperty("state", r.state() == null ? "" : r.state().name());
            j.addProperty("task", safe(r.task()));
            j.addProperty("step", safe(r.step()));
            j.addProperty("reason", safe(r.reason()));
            j.addProperty("advice", safe(r.advice()));
            j.addProperty("detail", safe(r.detail()));
            return j;
        } catch (Throwable t) {
            return error(t);
        }
    }

    private static JsonObject job(ProductionJob job) {
        if (job == null) return null;
        JsonObject j = new JsonObject();
        j.addProperty("state", job.getState() == null ? "" : job.getState().name());
        try {
            ProductionPlan plan = job.getPlan();
            if (plan != null) {
                if (plan.target != null) {
                    String name = plan.target.displayName;
                    j.addProperty("target", name == null || name.isEmpty() ? plan.target.registryId : name);
                }
                j.addProperty("targetCount", plan.targetCount);
                j.addProperty("stageCount", plan.stages == null ? 0 : plan.stages.size());
            }
        } catch (Throwable ignored) {
        }
        j.addProperty("step", safe(job.getCurrentStepText()));
        j.addProperty("stageIndex", job.getCurrentStageIndex());
        j.addProperty("completedStages", job.getCompletedStageCount());
        j.addProperty("runningMachines", job.getRunningMachineCount());
        j.addProperty("failureReason", safe(job.getFailureReason()));
        j.addProperty("paused", job.isPausedOrSuspended());
        j.addProperty("userPaused", job.isUserPaused());
        j.addProperty("furnaceSuspended", job.isFurnaceSuspended());
        return j;
    }

    private static JsonObject projection(GhostProjection p) {
        if (p == null) return null;
        JsonObject j = new JsonObject();
        j.addProperty("label", safe(p.groupLabel));
        j.add("pos", pos(p.pos));
        j.addProperty("status", p.getStatus() == null ? "" : p.getStatus().name());
        j.addProperty("detail", safe(p.getStatusDetail()));
        j.addProperty("failCount", p.getFailCount());
        j.addProperty("retryAfterMs", p.getRetryAfterMs());
        return j;
    }

    private static JsonObject demolition(DemolitionManager.DemolitionTarget d) {
        if (d == null) return null;
        JsonObject j = new JsonObject();
        j.addProperty("label", safe(d.label));
        j.add("pos", pos(d.pos));
        j.addProperty("status", d.getStatus() == null ? "" : d.getStatus().name());
        j.addProperty("detail", safe(d.getStatusDetail()));
        j.addProperty("failCount", d.getFailCount());
        return j;
    }

    private static JsonObject maintenance(MultiblockMaintenanceAction a) {
        if (a == null) return null;
        JsonObject j = new JsonObject();
        j.addProperty("mode", a.getMode() == null ? "" : a.getMode().name());
        j.addProperty("watchId", safe(a.getWatchId()));
        j.add("controllerPos", pos(a.getControllerPos()));
        j.addProperty("statusText", safe(a.getStatusText()));
        j.addProperty("failureReason", safe(a.getFailureReason()));
        return j;
    }

    private static JsonObject pos(BlockPos3 p) {
        if (p == null) return new JsonObject();
        JsonObject o = new JsonObject();
        o.addProperty("x", p.x);
        o.addProperty("y", p.y);
        o.addProperty("z", p.z);
        return o;
    }

    private static JsonObject error(Throwable t) {
        JsonObject e = new JsonObject();
        e.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
        return e;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
