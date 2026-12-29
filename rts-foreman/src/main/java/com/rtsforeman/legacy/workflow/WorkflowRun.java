package com.rtsforeman.legacy.workflow;

import java.util.ArrayList;
import java.util.List;

/**
 * 工作流触发后生成的「工单」运行记录（2026-12-24 v2）。
 *
 * <p>语义：工作流定义（图）本身不是工单；每次条件命中，按命中的条件汇总出任务列表，
 * 生成一张本类表示的工单（`id = wfrun:…`，`source = workflow`），**自动开始执行**，
 * 无需确认；完成后归档（见 {@link WorkflowRunSource} → TaskHub → WorkOrderStore）。</p>
 *
 * <p>纯数据（Gson 直写 JSON 落 SQLite workflow_runs 表）。</p>
 */
public final class WorkflowRun {
    public static final String STATE_PAUSED = "PAUSED";
    // Pre-MES BLOCKED and FAILED were terminal records. Preserve their original state as history.
    public int mesVersion;
    public long recheckAt;
    public int blockedSnapshot;
    public transient long nextSnapshotAt;
    public boolean archived() {
        return mesVersion == 0 && (STATE_BLOCKED.equals(state) || STATE_FAILED.equals(state));
    }
    public java.util.List<String> history = new java.util.ArrayList<>();
    public boolean closed() {
        return archived() || STATE_DONE.equals(state) || STATE_CANCELLED.equals(state);
    }
    public static final String STATE_QUEUED = "QUEUED";
    public static final String STATE_RUNNING = "RUNNING";
    public static final String STATE_DONE = "DONE";
    public static final String STATE_FAILED = "FAILED";
    public static final String STATE_BLOCKED = "BLOCKED";
    public static final String STATE_CANCELLED = "CANCELLED";

    public String id = "";
    public String workflowId = "";
    public String workflowName = "";
    public String worldKey = "";
    public int dim;
    public int x, y, z;
    public String targetName = "";
    /** QUEUED / RUNNING / DONE / FAILED / BLOCKED / CANCELLED */
    public String state = STATE_QUEUED;
    public String lastError = "";
    public long createdAt;
    public long updatedAt;
    public List<Task> tasks = new ArrayList<>();

    public static boolean isTerminal(String state) {
        return STATE_DONE.equals(state) || STATE_FAILED.equals(state)
                || STATE_BLOCKED.equals(state) || STATE_CANCELLED.equals(state);
    }

    public String title() {
        String n = workflowName == null || workflowName.isEmpty() ? workflowId : workflowName;
        String t = targetName == null || targetName.isEmpty() ? "目标" : targetName;
        return n + " · " + t + " @(" + x + "," + y + "," + z + ")";
    }

    public Task task(String id) {
        if (id == null) return null;
        for (Task t : tasks) {
            if (t != null && id.equals(t.id)) return t;
        }
        return null;
    }

    /** 第一条未完成的任务（没有 → null，表示整单完成）。 */
    public Task currentTask() {
        for (Task t : tasks) {
            if (t == null) continue;
            if (isTaskTerminal(t.state)) continue;
            return t;
        }
        return null;
    }

    public static boolean isTaskTerminal(String s) {
        return "DONE".equals(s) || "FAILED".equals(s) || "BLOCKED".equals(s) || "SKIPPED".equals(s);
    }

    public static final class Task {
        public String id = "";
        /** FILL_WATER / CLEAR_ASH / REFUEL（文字，不走 TaskKind 枚举）。 */
        public String kind = "";
        public String title = "";
        /** QUEUED / RUNNING / DONE / FAILED / BLOCKED */
        public String state = STATE_QUEUED;
        public String detail = "";
        /**
         * 动作子阶段：fetch（从仓储取料中）/ fetch_empty（取空桶中）/ waterfill（空桶接水中）/
         * craft_empty（自动做桶中）/ put（倒水或装填中）/ clear（开 GUI 清灰中）。
         */
        public String phase = "";
        /**
         * FILL_WATER 的 craft_empty 阶段：本工单自己创建的生产队列条目 id（只用于清理这一条，
         * 绝不碰玩家/其它自动化的订单）。空串 = 无/已清理。
         */
        public String craftEntryId = "";
        /** craft_empty 开始时间（超时计时；玩家开容器界面等待时顺延）；旧 JSON 缺省 0 → 首次观察时补记。 */
        public long craftStartedAtMs = 0L;
        /** craft_empty 已尝试次数（同一任务最多自动做桶 1 次，防重入）；旧 JSON 缺省 0。 */
        public int craftAttempts = 0;
        public int retries;
        /** 任务开始前的读数（水位 mB / 燃料数 / 灰烬数），完成时对比用。 */
        public int before = -1;
        public int progressDone;
        public int progressTotal;
        public String progressUnit = "";
        /** 该任务来自哪条任务节点（task id），排障用。 */
        public String nodeId = "";
    }
}
