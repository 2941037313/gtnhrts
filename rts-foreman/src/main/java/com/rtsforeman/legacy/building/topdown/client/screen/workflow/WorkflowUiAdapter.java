package com.rtsforeman.legacy.building.topdown.client.screen.workflow;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.production.execution.ProductionJob;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.building.topdown.client.controller.ClientRtsController;
import com.rtsforeman.legacy.ui.core.workflow.WorkflowUiAction;
import com.rtsforeman.legacy.ui.core.workflow.WorkflowUiReducer;
import com.rtsforeman.legacy.ui.core.workflow.WorkflowUiRow;
import com.rtsforeman.legacy.ui.core.workflow.WorkflowUiState;
import com.rtsforeman.legacy.ui.core.workflow.WorkflowUiTransition;
import net.minecraft.util.EnumChatFormatting;

import java.util.ArrayList;
import java.util.List;

/**
 * 重构后的 C4 工作流面板适配器：实时展示自动合成（{@link ProductionJob}）
 * 与合法幽灵投影（{@link ProjectionManager}）的建造进度，全程零服务端发包。
 */
final class WorkflowUiAdapter {
    private static final int ENTRY_AUTO_CRAFT = 1;
    private static final int ENTRY_PROJECTIONS = 2;

    private WorkflowUiAdapter() {
    }

    static WorkflowUiState snapshot(ClientRtsController controller) {
        List<WorkflowUiRow> rows = new ArrayList<>();

        ProductionJob job = TaskManager.get().getActiveJob();
        if (job != null) {
            int total = Math.max(1, job.getPlan() != null ? job.getPlan().stages.size() : 1);
            int done = Math.max(0, Math.min(total, job.getCompletedStageCount()));
            int remaining = Math.max(0, total - done);
            String label = (job.getPlan() != null && job.getPlan().rootTree != null)
                    ? job.getPlan().rootTree.item.displayName
                    : (job.getPlan() != null ? job.getPlan().summary : "Auto-Craft");
            String progress = done + "/" + total + " " + trimStep(job.getCurrentStepText());
            rows.add(new WorkflowUiRow(
                    ENTRY_AUTO_CRAFT,
                    "auto_craft",
                    RtsI18n.trf("gtnhrts.workflow.craft_row", "Craft: %s", label),
                    progress,
                    done, total, 0, remaining,
                    false, false, false, false));
        }

        int totalProj = ProjectionManager.get().size();
        if (totalProj > 0) {
            int pending = ProjectionManager.get().countPendingOrActive();
            int failed = ProjectionManager.get().countFailed();
            boolean paused = !ProjectionManager.get().isAutoBuildEnabled();
            GhostProjection active = TaskManager.get().getActiveProjection();
            String detail = active != null
                    ? active.itemKey.displayName
                    : (paused ? RtsI18n.tr("gtnhrts.paused", "PAUSED")
                              : RtsI18n.tr("gtnhrts.workflow.waiting", "Queued"));
            rows.add(new WorkflowUiRow(
                    ENTRY_PROJECTIONS,
                    "projection_build",
                    RtsI18n.trf("gtnhrts.workflow.proj_row", "Projections (%d)", totalProj),
                    detail,
                    Math.max(0, totalProj - pending - failed),
                    totalProj, failed, pending,
                    false, paused, false, true));
        }

        return new WorkflowUiState(true, !rows.isEmpty(), rows);
    }

    static WorkflowUiTransition dispatch(ClientRtsController controller,
                                         WorkflowUiState state, WorkflowUiAction action) {
        WorkflowUiTransition transition = WorkflowUiReducer.apply(state, action);
        switch (transition.command) {
            case TOGGLE_PAUSED:
                if (action.entryId == ENTRY_PROJECTIONS) {
                    boolean next = ProjectionManager.get().toggleAutoBuild();
                    ProjectionManager.postHudToast(RtsI18n.tr(
                            next ? "chat.gtnhrts.projection.auto_enabled" : "chat.gtnhrts.projection.auto_paused",
                            next ? "[GTNH-RTS] Auto-build projections: ON" : "[GTNH-RTS] Auto-build projections: PAUSED"));
                } else if (action.entryId == ENTRY_AUTO_CRAFT) {
                    TaskManager.get().stopAll(true);
                }
                break;
            case DELETE:
                if (action.entryId == ENTRY_AUTO_CRAFT) {
                    TaskManager.get().stopAll(true);
                } else if (action.entryId == ENTRY_PROJECTIONS) {
                    int count = ProjectionManager.get().size();
                    ProjectionManager.get().clearAll();
                    TaskManager.get().stopAll(false);
                    ProjectionManager.postHudToast(RtsI18n.trf(
                            "chat.gtnhrts.projection.cleared", "[GTNH-RTS] Cleared %d ghost projection(s)", count));
                }
                break;
            default:
                break;
        }
        return transition;
    }

    private static String trimStep(String text) {
        if (text == null) return "";
        return text.length() <= 22 ? text : text.substring(0, 20) + "..";
    }
}
