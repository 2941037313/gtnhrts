package com.gtnhrts.ui.screen;

import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionTimeline;

import static com.gtnhrts.client.RtsI18n.zhEn;
import static com.gtnhrts.ui.screen.CommanderWidgets.*;

/** Shared labels for the NEI order sheet and live queue. All durations are game ticks. */
final class OrderTiming {
    private OrderTiming() {}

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

    static String bottleneck(ProductionPlan plan, ProductionTimeline time) {
        int index = time.bottleneck();
        if (index < 0) return "";
        var stage = plan.stages.get(index);
        return zhEn("瓶颈 #", "Bottleneck #") + (index + 1) + " · " + duration(time.step(index).remaining())
                + " · " + RtsI18n.machineName(stage.recipe.machineId) + " · " + stage.recipe.primaryOutput.displayName;
    }

    static String summary(ProductionPlan plan, ProductionTimeline time, boolean live) {
        String label = estimate(time, live) + " · " + plan.stages.size() + zhEn(" 道工序", " steps");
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
        String name = "#" + (index + 1) + " " + stage.recipe.primaryOutput.displayName + " "
                + HomeStatus.count(stage.recipe.primaryOutput, stage.expectedOutputCount);
        String machine = RtsI18n.machineName(stage.recipe.machineId);
        String status = status(step);
        String timing = times(step);
        int rightWidth = Math.min(Math.max(94, w / 3), 148);
        int leftWidth = w - rightWidth - 34;
        strong(name, 26, 0, leftWidth, 16, 12, p.ink);
        text((bottleneck ? zhEn("瓶颈 · ", "Bottleneck · ") : "") + machine,
                26, 16, leftWidth, 16, 11, bottleneck ? p.trmWarn() : p.muted);
        right(status, w - rightWidth - 4, 0, rightWidth, 16, 11, ink);
        right(timing, w - rightWidth - 4, 16, rightWidth, 16, 11, p.muted);
        rect(0, h - 1, w, 1, 0, p.trmHairline());
        if (step.state() == ProductionTimeline.State.ACTIVE)
            rect(0, h - 2, w * step.percent() / 100, 2, 0, ink);
        if (hover) {
            String detail = name + "\n" + machine + " · " + status + "\n"
                    + (step.state() == ProductionTimeline.State.PENDING ? zhEn("预计用时 ", "Estimate ")
                    : zhEn("已用 / 预计 ", "Elapsed / estimate ")) + timing;
            if (step.state() == ProductionTimeline.State.ACTIVE) {
                detail += "\n" + zhEn("已收货 ", "Received ") + step.received() + " / " + stage.expectedOutputCount;
                if (step.estimated()) detail += "\n" + zhEn("~ 按机器运转时间估算，收货后才算完成。",
                        "~ Based on machine activity. Completion requires a receipt.");
            }
            if (bottleneck) detail += "\n" + zhEn("这是预计完工路径上最耗时的一步。", "Longest step on the critical path.");
            k.tooltip(detail);
        }
    }
}
