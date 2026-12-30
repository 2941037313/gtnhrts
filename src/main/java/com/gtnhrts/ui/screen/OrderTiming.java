package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;
import com.gtnhrts.ui.glass.CommanderSkin;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Shared labels for the NEI order sheet and live queue. All durations are game ticks. */
final class OrderTiming {
    private OrderTiming() {}

    static boolean live(ProductionPlan plan) {
        var running = TaskManager.get().getActiveJob();
        return running != null && running.getPlan() == plan;
    }

    static ProductionTimeline timeline(ProductionPlan plan) {
        var running = TaskManager.get().getActiveJob();
        return running != null && running.getPlan() == plan ? running.timeline() : plan.timeline();
    }

    static String duration(long ticks) {
        return clock(ticks <= 0 ? 0 : 1 + (ticks - 1) / 20);
    }

    private static String clock(long seconds) {
        long hours = seconds / 3600;
        return (hours > 0 ? hours + ":" + pair(seconds / 60 % 60) : seconds / 60)
                + ":" + pair(seconds % 60);
    }

    private static String pair(long n) { return n < 10 ? "0" + n : Long.toString(n); }

    static String estimate(ProductionTimeline time, boolean live) {
        if (time.overdue() && time.remainingTicks() <= 1) return zhEn("待确认", "Confirming");
        return (live ? zhEn("剩余约 ", "Left ~") : zhEn("预计 ", "Est. ")) + duration(time.remainingTicks());
    }

    // A failed plan can have a diagnostic tree but no validated machine assignment.
    static String awaitingEstimate(ProductionPlan plan) {
        if (plan == null) return zhEn("正在估时…", "Estimating…");
        if (plan.success) return zhEn("无需加工", "No processing");
        return switch (OrderMaterials.status(plan, false)) {
            case NO_DEVICE -> zhEn("补齐设备后估时", "Estimate needs machines");
            case SHORT -> zhEn("补齐材料后估时", "Estimate needs materials");
            default -> zhEn("确定做法后估时", "Estimate needs recipes");
        };
    }

    static String productMachine(ProductionPlan plan) {
        var root = plan.rootTree;
        if (root != null && root.isKitRoot()) return "";
        for (int i = plan.stages.size() - 1; i >= 0; i--) {
            var stage = plan.stages.get(i);
            if (root != null && root.recipe != null
                    ? root.recipe.physical().sameIndexedRecipe(stage.recipe.physical())
                    : stage.recipe.primaryOutput.matches(plan.target)) return machine(stage);
        }
        return root != null && root.recipe != null ? RtsI18n.machineName(root.recipe.machineId) : "";
    }

    static String machine(ProductionPlan.PlannedStage stage) {
        return stage.station != null && stage.station.displayName != null && !stage.station.displayName.isBlank()
                ? stage.station.displayName : RtsI18n.machineName(stage.recipe.machineId);
    }

    static String bottleneck(ProductionPlan plan, ProductionTimeline time) {
        int index = time.bottleneck();
        if (index < 0) return "";
        var stage = plan.stages.get(index);
        return zhEn("瓶颈 #", "Bottleneck #") + (index + 1) + " · " + duration(time.step(index).remaining())
                + " · " + RecipeLabels.name(stage.recipe.primaryOutput) + " · " + machine(stage);
    }

    static String progress(ProductionTimeline time) {
        return zhEn("进行中 ", "Active ") + time.activeCount()
                + zhEn(" · 待处理 ", " · Pending ") + time.pendingCount()
                + zhEn(" · 已完成 ", " · Done ") + time.doneCount();
    }

    // Rows keep the actual step number. Rebind icons and labels together when work begins or finishes.
    static int[] displayOrder(ProductionTimeline time) {
        int active = 0, pending = time.activeCount(), done = pending + time.pendingCount();
        int[] result = new int[done + time.doneCount()];
        for (int i = 0; i < result.length; i++) {
            int slot = switch (time.step(i).state()) {
                case ACTIVE -> active++;
                case PENDING -> pending++;
                case DONE -> done++;
            };
            result[slot] = i;
        }
        return result;
    }

    static String compact(ProductionTimeline time) {
        return time.overdue() && time.remainingTicks() <= 1 ? zhEn("待确认", "Confirming")
                : "≈" + duration(time.remainingTicks());
    }

    static String summary(ProductionPlan plan, ProductionTimeline time, boolean live) {
        String label = estimate(time, live) + " · " + plan.stages.size() + zhEn(" 道工序", " steps");
        if (live) label += "\n" + progress(time) + zhEn(" · 工作量 ", " · Work ") + time.workPercent() + "%";
        if (time.bottleneck() >= 0) label += "\n" + bottleneck(plan, time);
        if (time.overdue()) label += "\n" + zhEn("有工序已达预计用时，仍在等待收货确认。",
                "An estimated finish has passed. Waiting for confirmation.");
        return label + "\n" + zhEn("按材料依赖与机器并行计算，不含走路、缺电和网络等待。",
                "Processing estimate with parallel machines. Travel, power and network delays are excluded.");
    }

    static String queue(long ticks, boolean partial, boolean shortLabel) {
        if (ticks == 0 && partial) return zhEn("待估算", "Pending");
        return (shortLabel ? "" : zhEn("剩余 ", "Left ")) + (partial ? "≥" : "≈") + duration(ticks);
    }

    static String status(ProductionTimeline.Step step) {
        return switch (step.state()) {
            case DONE -> zhEn("已完成", "Done");
            case PENDING -> zhEn("待处理", "Pending");
            case ACTIVE -> zhEn("进行中 ", "Active ") + (step.estimated() ? "~" : "") + step.percent() + "%";
        };
    }

    static String times(ProductionTimeline.Step step) {
        return (step.state() == ProductionTimeline.State.PENDING ? zhEn("约 ", "~")
                : clock(step.elapsed() / 20) + " / ") + duration(step.duration());
    }

    static void drawStep(CommanderWidgets k, ProductionPlan plan, ProductionTimeline time,
                         int index, int w, int h, boolean hover) {
        var stage = plan.stages.get(index);
        var step = time.step(index);
        var p = k.colors;
        boolean bottleneck = index == time.bottleneck();
        int ink = switch (step.state()) {
            case DONE -> p.trmOk();
            case ACTIVE -> p.accent;
            case PENDING -> p.muted;
        };
        var output = stage.recipe.primaryOutput;
        String name = "#" + (index + 1) + " " + RecipeLabels.name(output);
        String machine = machine(stage);
        String amount = OrderMaterials.amount(output, stage.expectedOutputCount);
        if (step.state() == ProductionTimeline.State.ACTIVE)
            amount = OrderMaterials.amount(output, step.received()) + " / " + amount;
        String status = status(step);
        String timing = times(step);
        int rightWidth = Math.min(Math.max(105, w / 3), 146);
        int left = 33, leftWidth = w - rightWidth - left - 8;
        int line = (h - 5) / 2;
        if (hover) rect(0, 0, w, h - 1, 3, p.hover);
        if (leftWidth >= 183) {
            int width = Math.min(leftWidth / 2, 116);
            strong(name, left, 0, leftWidth - width, line, 12, p.ink);
            right(amount, left + leftWidth - width, 0, width, line, 11, p.muted);
        } else strong(name + " · " + amount, left, 0, leftWidth, line, 12, p.ink);
        text((bottleneck ? zhEn("瓶颈 · ", "Bottleneck · ") : "") + machine,
                left, line, leftWidth, line, 11, bottleneck ? p.trmWarn() : p.muted);
        right(status, w - rightWidth - 4, 0, rightWidth, line, 11, ink);
        right(timing, w - rightWidth - 4, line, rightWidth, line, 11, p.muted);
        if (step.state() == ProductionTimeline.State.ACTIVE)
            CommanderSkin.progressBar(p, left, h - 5, w - left - 4, 4, step.percent() / 100d, ink, true);
        else rect(0, h - 1, w, 1, 0, p.trmHairline());
        if (hover) {
            String detail = name + " · " + amount + "\n" + machine
                    + (stage.station == null || stage.station.pos == null ? "" : " " + stage.station.pos)
                    + " · " + status + "\n"
                    + (step.state() == ProductionTimeline.State.PENDING ? zhEn("预计用时 ", "Estimate ")
                    : zhEn("已用 / 预计 ", "Elapsed / estimate ")) + timing;
            if (step.state() == ProductionTimeline.State.PENDING) {
                int wait = time.waitsFor(index);
                detail += wait < 0 ? "\n" + zhEn("材料依赖已就绪", "Dependencies ready")
                        : "\n" + zhEn("预计等待 #", "Waiting for #") + (wait + 1) + " · "
                        + RecipeLabels.name(plan.stages.get(wait).recipe.primaryOutput)
                        + zhEn(" · 约 ", " · ~") + duration(time.startInTicks(index));
            } else if (step.state() == ProductionTimeline.State.ACTIVE) {
                detail += "\n" + zhEn("已收货 ", "Received ") + amount
                        + zhEn(" · 剩余约 ", " · ~") + duration(step.remaining());
                if (step.estimated()) detail += "\n" + zhEn("~ 按机器运转时间估算，收货后才算完成。",
                        "~ Based on machine activity. Completion requires a receipt.");
            }
            if (bottleneck) detail += "\n" + zhEn("这是预计完工路径上最耗时的一步。", "Longest step on the critical path.");
            k.tooltip(detail);
        }
    }
}
