package com.rtsforeman.legacy.craftorder;

import com.rtsforeman.legacy.building.construction.BuildOrderStore;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.workflow.WorkflowGate;
import com.rtsforeman.legacy.workflow.WorkflowRun;
import com.rtsforeman.legacy.workflow.WorkflowRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

/** Client-thread read model. Never dispatch, retry or deserialize cached plans from the overlay. */
public record WorkOrderHudSnapshot(String title, ItemStack icon, String state, int done, int total,
                                   String previous, String current, List<String> next, String progress, String action) {
    public static WorkOrderHudSnapshot read(Minecraft mc) {
        if (mc.theWorld == null || mc.thePlayer == null) return null;
        CraftOrder head = null;
        for (CraftOrder o : CraftOrderStore.get().list()) {
            if (o == null || CraftOrder.STATE_CANCELLED.equals(o.state) || CraftOrder.STATE_DONE.equals(o.state)
                    || !CraftOrderService.inWorld(o)) continue;
            head = o;
            break;
        }
        if (head != null && "RUNNING".equals(head.phase())) return craft(head);
        WorkflowRun fallback = null;
        String world = BuildOrderStore.currentWorldKey(mc);
        for (WorkflowRun run : WorkflowRuntime.get().snapshotRuns()) {
            if (run.dim != mc.theWorld.provider.dimensionId || world == null || !world.equals(run.worldKey)
                    || run.closed() || run.tasks == null) continue;
            if (WorkflowRun.STATE_RUNNING.equals(run.state)) return workflow(run);
            if (fallback == null) fallback = run;
        }
        if (head != null) return craft(head);
        return fallback == null ? null : workflow(fallback);
    }

    private static String text(String s, String fallback) {
        return s == null || s.isBlank() ? fallback : s;
    }

    private static WorkOrderHudSnapshot craft(CraftOrder o) {
        CraftOrderTask cur = o.executing();
        int done = 0;
        String previous = "", title = o.title;
        List<String> next = new ArrayList<>(3);
        ItemStack icon = null;
        if (o.targetItemKey != null && !o.targetItemKey.isEmpty()) {
            try {
                ItemKey key = ItemKey.fromCanonicalKey(o.targetItemKey);
                if (key != null) icon = ItemKeyAdapter.toStack(key);
            } catch (RuntimeException ignored) {
                // A legacy item id must not hide the rest of the order.
            }
        }
        if (o.temporary != null) for (CraftOrderTask t : o.temporary)
            if (t != cur && !t.isTerminal() && next.size() < 3) next.add(t.title);
        boolean after = cur != o.currentTask();
        for (CraftOrderTask t : o.tasks) {
            if (t.root && t.itemName != null && o.targetName != null && !o.targetName.isEmpty())
                title = title.replace(o.targetName, t.itemName);
            if ("DONE".equals(t.state) || "SKIPPED".equals(t.state)) {
                done++;
                if ("DONE".equals(t.state)) previous = t.title;
            }
            if (t == cur) after = true;
            else if (after && !t.isTerminal() && next.size() < 3) next.add(t.title);
        }
        String phase = o.phase();
        String action = text(o.lastError, cur == null ? "" : text(cur.detail, ""));
        String progress = "";
        var job = cur == null ? null : TaskManager.get().activeJobFor(cur.refId);
        if (job != null) {
            progress = "内部工序  " + job.getCompletedStageCount() + " / " + job.getPlan().stages.size();
            if ("RUNNING".equals(phase)) {
                action = job.hudAction();
                if (job.isUserPaused()) phase = "PAUSED";
                else if (action.startsWith("自动归仓")) phase = "DEPOSIT";
                else if (action.startsWith("等待")) phase = "WAIT";
            }
        }
        long now = System.currentTimeMillis();
        var gate = WorkflowGate.get();
        if (CraftOrder.STATE_ACTIVE.equals(o.state) && !gate.allows(now)) {
            phase = "WAIT";
            long seconds = (gate.waitRemainingMs(now) + 999) / 1000;
            action = gate.playerControl() ? "玩家正在操作" : seconds > 0 ? "等待空闲 · " + seconds + " 秒" : "自动执行已关闭";
        }
        return new WorkOrderHudSnapshot(title, icon, phase, done, o.tasks.size(), previous,
                cur == null ? "复核工单" : (cur == o.currentTask() ? "" : "临时 · ") + cur.title,
                next, progress, action);
    }

    private static WorkOrderHudSnapshot workflow(WorkflowRun run) {
        int done = 0;
        String previous = "", progress = "", action = run.lastError;
        List<String> next = new ArrayList<>(3);
        WorkflowRun.Task cur = null;
        for (var t : run.tasks) {
            if (t == null) continue;
            if ("DONE".equals(t.state) || "SKIPPED".equals(t.state)) {
                done++;
                if ("DONE".equals(t.state)) previous = t.title;
            } else if (cur == null) {
                cur = t;
                action = text(action, t.detail);
                if (t.progressTotal > 0) progress = "进度  " + t.progressDone + " / " + t.progressTotal + text(t.progressUnit, "");
            } else if (next.size() < 3) next.add(t.title);
        }
        return new WorkOrderHudSnapshot(run.title(), null, run.state, done, run.tasks.size(), previous,
                cur == null ? "等待调度" : cur.title, next, progress, text(action, ""));
    }
}
