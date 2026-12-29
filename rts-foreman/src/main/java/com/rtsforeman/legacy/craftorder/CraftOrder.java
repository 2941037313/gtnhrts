package com.rtsforeman.legacy.craftorder;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 合成树工单（docs/2026-12-24-craftorder-contract.md §2）。
 *
 * <p>一条工单 = 用户下单的目标 + 下单时缓存的有编号任务列表（{@link #tasks}）+ 当前指针
 * （{@link #pointerTaskId}，当前任务 seq 的字符串形式，或 "-1"）+ 只追加的 history。</p>
 */
public class CraftOrder {
    // 原记录缺省沿用合成、新增生产、允许补机。
    public String source = "CRAFT";
    public String quantityMode = "PRODUCE";
    public boolean allowMachines = true;
    public com.rtsforeman.legacy.production.recipe.ToolPolicy toolPolicy;
    public Integer dimension;
    public boolean started;
    public long retryAt;
    public long recheckAt;
    public transient int blockedSnapshot;
    public java.util.List<CraftOrderTask> temporary = new java.util.ArrayList<>();

    public CraftOrderTask executing() {
        if (temporary != null && !temporary.isEmpty()) return temporary.get(0);
        return currentTask();
    }

    public String phase() {
        if (!STATE_ACTIVE.equals(state)) return state;
        CraftOrderTask t = executing();
        if (t != null && CraftOrderTask.STATE_RUNNING.equals(t.state)) return "RUNNING";
        return started ? "CHECKING" : "QUEUED";
    }

    public static final String STATE_ACTIVE = "ACTIVE";
    /** 暂停：运行时不再推进（pickActiveOrder 只认 ACTIVE）；点「继续」回 ACTIVE。 */
    public static final String STATE_PAUSED = "PAUSED";
    public static final String STATE_BLOCKED = "BLOCKED";
    public static final String STATE_DONE = "DONE";
    public static final String STATE_FAILED = "FAILED";
    public static final String STATE_CANCELLED = "CANCELLED";

    /** uuid */
    public String id;
    /** "合成 石头 ×1" */
    public String title;
    public String targetItemKey;
    public String targetName;
    public int targetCount;
    /** ACTIVE / BLOCKED / DONE / FAILED / CANCELLED */
    public String state;
    /** 当前任务 seq（int 的字符串形式）或 "-1" */
    public String pointerTaskId;
    /** 下单时缓存的有编号任务列表（seq 1..n；修复只动当前及之后，不重排已有编号） */
    public List<CraftOrderTask> tasks;
    /** 只追加历史 {seq, kind, title, state, detail, at} */
    public List<CraftOrderHistory> history;
    public String lastError;
    public String createdAt;
    public String updatedAt;
    public String worldKey;

    public CraftOrder() {}

    /** 当前指针指向的 seq；无指针 / 非法时返回 -1。 */
    public int pointerSeq() {
        String raw = pointerTaskId;
        if (raw == null) return -1;
        try {
            return Integer.parseInt(raw.trim());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    /** 当前指针指向的任务；找不到时返回 null。 */
    public CraftOrderTask currentTask() {
        return taskBySeq(pointerSeq());
    }

    public CraftOrderTask taskBySeq(int seq) {
        if (seq <= 0 || tasks == null) return null;
        for (CraftOrderTask t : tasks) {
            if (t != null && t.seq == seq) return t;
        }
        return null;
    }

    public int indexOfSeq(int seq) {
        if (tasks == null) return -1;
        for (int i = 0; i < tasks.size(); i++) {
            CraftOrderTask t = tasks.get(i);
            if (t != null && t.seq == seq) return i;
        }
        return -1;
    }

    /** 第一个指定状态的任务；没有返回 null。 */
    public CraftOrderTask firstTaskInState(String state) {
        if (tasks == null || state == null) return null;
        for (CraftOrderTask t : tasks) {
            if (t != null && state.equals(t.state)) return t;
        }
        return null;
    }

    /** 第一个还没完成（非 DONE / SKIPPED）的任务；都完成时返回 null。 */
    public CraftOrderTask firstUnfinished() {
        if (tasks == null) return null;
        for (CraftOrderTask t : tasks) {
            if (t == null) continue;
            if (CraftOrderTask.STATE_DONE.equals(t.state) || CraftOrderTask.STATE_SKIPPED.equals(t.state)) continue;
            return t;
        }
        return null;
    }

    /** 列表里排在 seq 之后、第一个还没完成的任务；没有则 null。 */
    public CraftOrderTask nextUnfinishedAfter(int seq) {
        if (tasks == null) return null;
        int idx = indexOfSeq(seq);
        int start = idx < 0 ? 0 : idx + 1;
        for (int i = start; i < tasks.size(); i++) {
            CraftOrderTask t = tasks.get(i);
            if (t == null) continue;
            if (CraftOrderTask.STATE_DONE.equals(t.state) || CraftOrderTask.STATE_SKIPPED.equals(t.state)) continue;
            return t;
        }
        return null;
    }

    /** 追加一条 history（只追加，随历史工单手动删除）。 */
    public void addHistory(CraftOrderTask task, String state, String detail, long nowMs) {
        if (history == null) history = new ArrayList<>();
        history.add(new CraftOrderHistory(
                task == null ? -1 : task.seq,
                task == null ? "" : CraftOrderUtil.nz(task.kind),
                task == null ? "" : CraftOrderUtil.nz(task.title),
                state,
                detail,
                iso(nowMs)));

    }

    /** 缺失字段补默认值（加载旧文件 / 手写 JSON 时容错；不抛异常）。 */
    public static void normalize(CraftOrder o) {
        if (o == null) return;
        if (o.id == null) o.id = "";
        if (o.title == null) o.title = "";
        if (o.targetItemKey == null) o.targetItemKey = "";
        if (o.targetName == null) o.targetName = "";
        if (o.state == null || o.state.trim().isEmpty()) {
            // 状态缺失时不要自动执行：置为 BLOCKED，等待显式 retry。
            o.state = STATE_BLOCKED;
            if (o.lastError == null || o.lastError.trim().isEmpty()) {
                o.lastError = "工单状态缺失（加载时置为 BLOCKED，可 retry）";
            }
        }
        if (o.pointerTaskId == null || o.pointerTaskId.trim().isEmpty()) o.pointerTaskId = "-1";
        if (o.temporary == null) o.temporary = new ArrayList<>();
        if (o.tasks == null) o.tasks = new ArrayList<>();
        if (o.history == null) o.history = new ArrayList<>();
        if (o.lastError == null) o.lastError = "";
        if (o.createdAt == null) o.createdAt = "";
        if (o.updatedAt == null) o.updatedAt = "";
        if (o.worldKey == null) o.worldKey = "";
        for (int i = 0; i < o.tasks.size(); i++) {
            CraftOrderTask t = o.tasks.get(i);
            if (t == null) continue;
            if (t.seq <= 0) t.seq = i + 1;
            if (t.kind == null) t.kind = "";
            if (t.title == null) t.title = "";
            if (t.itemKey == null) t.itemKey = "";
            if (t.itemName == null) t.itemName = "";
            if (t.machineId == null) t.machineId = "";
            if (t.machineName == null) t.machineName = "";
            if (t.deviceId == null) t.deviceId = "";
            if (t.state == null || t.state.trim().isEmpty()) t.state = CraftOrderTask.STATE_PENDING;
            if (t.detail == null) t.detail = "";
            if (t.origin == null || t.origin.trim().isEmpty()) t.origin = CraftOrderTask.ORIGIN_INITIAL;
            if (t.createdAt == null) t.createdAt = "";
        }
        for (int i = 0; i < o.history.size(); i++) {
            CraftOrderHistory h = o.history.get(i);
            if (h == null) {
                o.history.set(i, new CraftOrderHistory());
                h = o.history.get(i);
            }
            if (h.kind == null) h.kind = "";
            if (h.title == null) h.title = "";
            if (h.state == null) h.state = "";
            if (h.detail == null) h.detail = "";
            if (h.at == null) h.at = "";
        }
    }

    /** epoch ms → ISO-8601 UTC 字符串（展示用）。 */
    public static String iso(long ms) {
        try {
            return Instant.ofEpochMilli(ms).toString();
        } catch (Throwable ignored) {
            return Long.toString(ms);
        }
    }

    public static String nowIso() {
        return iso(System.currentTimeMillis());
    }

    @Override
    public String toString() {
        return "CraftOrder{" + id + " " + title + " " + state + " pointer=" + pointerTaskId + "}";
    }
}
