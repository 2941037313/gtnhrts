package com.gtnhrts.production.execution;

import com.gtnhrts.production.execution.actions.CraftStationAction;
import com.gtnhrts.production.execution.actions.IExecutionStep;
import com.gtnhrts.production.execution.actions.MachineProcessAction;
import com.gtnhrts.production.execution.actions.StorageDepositAction;
import com.gtnhrts.production.execution.actions.StorageFetchAction;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.WorldStation;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.production.execution.TaskReport.State.*;
import static com.gtnhrts.production.execution.TaskReport.join;

/** Describe only observations already made by the scheduler. Rendering must not probe machines or advance timers. */
final class JobReports {
    private JobReports() {}

    static String target(ProductionPlan plan) {
        return TaskReport.amount(plan.rootTree != null && plan.rootTree.isKitRoot() ? plan.rootTree.item : plan.target, plan.targetCount);
    }

    static String stage(ProductionPlan plan, int index, WorldStation actual) {
        if (index < 0 || index >= plan.stages.size()) return "";
        var s = plan.stages.get(index);
        return TaskReport.stage(s, plan.stages.size(), actual == null ? s.station : actual);
    }

    static String action(ProductionPlan plan, int index, IExecutionStep step, BlockPos3 pos,
                         boolean load, boolean collect) {
        if (step instanceof StorageFetchAction fetch) {
            int requested = fetch.getRequestingStage();
            String what = zhEn("取料 ", "Fetch ") + fetch.requestedMaterial();
            return join(what + " " + TaskReport.position(fetch.getChestPos()), stage(plan, requested >= 0 ? requested : index, null));
        }
        if (step instanceof StorageDepositAction deposit)
            return join(zhEn("存仓 ", "Deposit ") + TaskReport.position(deposit.getChestPos()), stage(plan, index, null));
        WorldStation actual = step instanceof MachineProcessAction machine ? machine.getStation() : null;
        String phase = load ? zhEn("投料", "Load") : collect ? zhEn("收料或补料", "Collect or refill") : "";
        String where = stage(plan, index, actual);
        if (pos != null && !where.contains(pos.toString())) where = join(where, TaskReport.position(pos));
        return join(phase, where);
    }

    static TaskReport machine(ProductionPlan plan, ActiveMachineRun run, long tick) {
        String task = target(plan);
        String stage = TaskReport.stage(run.stage, plan.stages.size(), run.assignedStation);
        int active = run.observedActiveControllers();
        String progress = run.outputWaitText(tick);
        if (progress.isBlank()) progress = zhEn("已收 ", "Collected ") + run.collectedOutput + "/" + run.stage.expectedOutputCount;
        if (run.controllerCount() > 1) progress = join(progress,
                zhEn("运行控制器 ", "Active controllers ") + active + "/" + run.controllerCount());
        if (run.outputBlockedByInventory)
            return TaskReport.problem(WAITING, task, stage, zhEn("背包空间不足，暂时无法收料", "Inventory full, cannot collect"), progress);
        if (run.waitingForCellsVisits > 0)
            return TaskReport.problem(WAITING, task, stage, zhEn("收取流体需要空容器 ", "Need empty containers for ")
                    + run.waitingOutputFluidName, progress);
        if (run.oldBatchWake > 0)
            return new TaskReport(WAITING, task, stage, run.restartVisits > 0
                    ? zhEn("已保留投料，稍后回原机核对工作开关", "Inputs retained. Rechecking the original switch shortly")
                    : zhEn("等待原有加工结束", "Waiting for previous batch"), "", progress);
        if (run.hasRemainingInputsToLoad())
            return new TaskReport(WORKING, task, stage, zhEn("等待下一批投料", "Waiting to refill"), "", progress);
        if (active > 0)
            return new TaskReport(WORKING, task, stage, zhEn("机器加工中", "Processing"), "", progress);
        if (run.emptyCollectVisits == 0 && run.waitingForFirstOutput())
            return new TaskReport(WORKING, task, stage, zhEn("已投齐材料，等待首批产物", "Loaded, waiting for the first output"), "", progress);
        if (run.ticksToOutputCheck(tick) >= 0 && !run.isComplete()
                && (run.emptyCollectVisits >= 2 || (!run.everSawActivity && tick - run.loadedAtTick >= 120))) {
            return noOutput(plan, run, progress);
        }
        return new TaskReport(WORKING, task, stage, progress, "", "");
    }

    static TaskReport review(String task, String operation, IExecutionStep step, String reason) {
        String advice = step instanceof CraftStationAction
                ? zhEn("核对背包和合成格，收回余料和光标物品后点继续",
                "Check the grid and inventory. Put away leftovers and the cursor stack, then resume.")
                : step instanceof MachineProcessAction
                ? zhEn("核对背包和机器进出料槽，清空光标后点继续，勿重复投料",
                "Check inventory and machine inputs and outputs. Clear the cursor and resume without reloading.")
                : zhEn("核对窗口、背包和机器后手动继续", "Check the window, inventory and machine before resuming");
        return new TaskReport(HELD, task, operation, reason, advice, "");
    }

    static TaskReport noOutput(ProductionPlan plan, ActiveMachineRun run, String progress) {
        String task = target(plan);
        String stage = TaskReport.stage(run.stage, plan.stages.size(), run.assignedStation);
        String symptom = run.everSawActivity
                ? zhEn("机器曾运行，目前仍未收齐产物", "Machine ran, output not fully collected")
                : zhEn("已投料，尚未观察到启动或产出", "Loaded, no start or output observed");
        String check = run.everSawActivity
                ? zhEn("检查输出总线、流体仓、管道抽取和剩余空间", "Check output buses, hatches, extraction and space")
                : zhEn("检查配方、电路、结构和能源供应，客户端信号也可能延迟",
                        "Check recipe, circuit, structure and power. Client signals can lag");
        var sample = run.reading();
        if (sample != null && !sample.conflict()) {
            var work = sample.current().work();
            if (Boolean.TRUE.equals(sample.current().structure().incomplete())) {
                symptom = zhEn("控制器报告结构未成型", "Controller reports an incomplete structure");
                check = zhEn("检查机壳、线圈和仓口", "Check casings, coils and hatches");
            } else if (Boolean.FALSE.equals(work.allowed())) {
                symptom = zhEn("机器已禁止工作", "Machine disabled");
                check = zhEn("检查工作开关和红石控制", "Check the work switch and redstone control");
            } else if (Boolean.TRUE.equals(work.outputBlocked())) {
                symptom = zhEn("机器报告输出受阻", "Machine output blocked");
                check = zhEn("检查输出槽和下游空间", "Check output slots and downstream capacity");
            } else if (Boolean.TRUE.equals(work.ventBlocked())) {
                symptom = zhEn("蒸汽排气口被挡住了", "Steam vent obstructed");
                check = zhEn("清空排气口前方", "Clear the space in front of the vent");
            } else if (Boolean.TRUE.equals(work.stuttering())) {
                symptom = zhEn("机器供能断续", "Machine stuttering");
                check = zhEn("检查供能能否持续跟上消耗", "Check sustained power supply");
            }
        }
        return new TaskReport(WAITING, task, stage, symptom, check, progress);
    }

    static TaskReport budget(ProductionPlan plan, ProductionPlan.PlannedStage stage, WorldStation station,
                             long demand, long budget, String unit) {
        return new TaskReport(WAITING, target(plan), TaskReport.stage(stage, plan.stages.size(), station),
                zhEn("暂缓并行投料，预计需求 ", "Parallel load deferred, estimated demand ") + demand
                        + " > " + budget + " " + unit,
                zhEn("等待其他机器释放余量，或检查能源供应", "Wait for capacity or check the energy supply"),
                zhEn("按扫描到的供能预算估算，无法确认机器断电", "Based on scanned supply, not a confirmed outage"));
    }
}
