package com.rtsforeman.legacy.storage;

import com.rtsforeman.legacy.task.BlockedReason;
import com.rtsforeman.legacy.task.Task;
import com.rtsforeman.legacy.task.TaskHub;
import com.rtsforeman.legacy.task.TaskKind;
import com.rtsforeman.legacy.task.TaskState;
import com.rtsforeman.legacy.task.WorkOrder;
import com.rtsforeman.legacy.task.WorkOrderState;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 工单 / 任务持久化（SQLite）。
 *
 * <p>两张「当前」表 {@code work_orders / work_tasks} 只放非终态；进入终态时在同一个事务里搬到归档表
 * {@code work_order_history / work_task_history}，同时写一条 {@code work_order_events} 状态流转记录。</p>
 *
 * <p>{@link #sync(TaskHub.Snapshot)} 把 TaskHub 的只读快照同步进来（当前阶段快照来自 RTS 域适配器）：
 * 非终态 upsert；终态第一次出现 → 归档；快照里消失的活跃工单 → 以 STOPPED 归档。</p>
 */
public final class WorkOrderStore {
    public static final String REASON_DISAPPEARED = "从 RTS 快照消失（源方已移除）";

    private final RtsDatabase db;

    public WorkOrderStore(RtsDatabase db) {
        this.db = db;
    }

    public RtsDatabase database() {
        return db;
    }

    // ------------------------------------------------------------------ sync

    public synchronized int sync(TaskHub.Snapshot snapshot) throws SQLException {
        if (snapshot == null) return 0;
        final List<WorkOrder> orders = snapshot.orders;
        return db.tx(c -> {
            int archived = 0;
            Set<String> seen = new HashSet<>();
            for (WorkOrder wo : orders) {
                if (wo == null || wo.id == null) continue;
                seen.add(wo.id);
                if (wo.state != null && wo.state.isTerminal()) {
                    if (archive(c, wo, wo.state, now(), "")) archived++;
                } else {
                    upsertActive(c, wo);
                }
            }
            for (String id : activeIds(c)) {
                if (seen.contains(id)) continue;
                WorkOrder gone = readActive(c, id);
                if (gone == null) continue;
                gone.state = WorkOrderState.STOPPED;
                if (archive(c, gone, WorkOrderState.STOPPED, now(), REASON_DISAPPEARED)) archived++;
            }
            return archived;
        });
    }

    private static long now() {
        return System.currentTimeMillis();
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    /** 任务 kind 落库文字：工作流任务（FILL_WATER / CLEAR_ASH…）用 kindText，其余用 TaskKind 名。 */
    private static String kindText(Task t) {
        if (t == null) return "";
        if (t.kindText != null && !t.kindText.isEmpty()) return t.kindText;
        return t.kind == null ? "" : t.kind.name();
    }

    private void upsertActive(Connection c, WorkOrder wo) throws SQLException {
        String prev = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT state FROM work_orders WHERE id = ?")) {
            ps.setString(1, wo.id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) prev = rs.getString(1);
            }
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO work_orders (id, title, template, source, goal, state, created_at, updated_at)"
                        + " VALUES (?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET"
                        + " title=excluded.title, template=excluded.template, source=excluded.source,"
                        + " goal=excluded.goal, state=excluded.state, updated_at=excluded.updated_at")) {
            ps.setString(1, wo.id);
            ps.setString(2, str(wo.title));
            ps.setString(3, str(wo.template));
            ps.setString(4, str(wo.source));
            ps.setString(5, wo.goal == null ? "" : wo.goal);
            ps.setString(6, wo.state == null ? WorkOrderState.ACTIVE.name() : wo.state.name());
            ps.setLong(7, wo.createdAt);
            ps.setLong(8, wo.updatedAt);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM work_tasks WHERE work_order_id = ?")) {
            ps.setString(1, wo.id);
            ps.executeUpdate();
        }
        if (wo.tasks != null) {
            for (Task t : wo.tasks) insertTask(c, wo.id, t);
        }
        if (prev == null) event(c, wo.id, null, wo.state == null ? "" : wo.state.name(), "首次同步");
        else if (!prev.equals(wo.state == null ? "" : wo.state.name())) {
            event(c, wo.id, prev, wo.state == null ? "" : wo.state.name(), "");
        }
    }

    private void insertTask(Connection c, String woId, Task t) throws SQLException {
        if (t == null) return;
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT OR REPLACE INTO work_tasks (id, work_order_id, kind, title, state, phase, priority,"
                        + " progress_done, progress_total, progress_unit, blocked_code, blocked_text, blocked_shortages,"
                        + " depends_on, parent_task_id, emitted_by, ref_id, detail, attempts, created_at, updated_at)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, t.id);
            ps.setString(2, woId);
        ps.setString(3, kindText(t));
            ps.setString(4, str(t.title));
            ps.setString(5, t.state == null ? TaskState.QUEUED.name() : t.state.name());
            ps.setString(6, str(t.phase));
            ps.setInt(7, t.priority);
            ps.setInt(8, t.progressDone);
            ps.setInt(9, t.progressTotal);
            ps.setString(10, str(t.progressUnit));
            ps.setString(11, t.blockedReason == null ? "" : str(t.blockedReason.code));
            ps.setString(12, t.blockedReason == null ? "" : str(t.blockedReason.text));
            ps.setString(13, t.blockedReason == null ? "" : String.join("\n", t.blockedReason.shortages));
            ps.setString(14, t.dependsOn == null ? "" : String.join(",", t.dependsOn));
            ps.setString(15, str(t.parentTaskId));
            ps.setString(16, str(t.emittedBy));
            ps.setString(17, str(t.refId));
            ps.setString(18, str(t.detail));
            ps.setInt(19, t.attempts);
            ps.setLong(20, t.createdAt);
            ps.setLong(21, t.updatedAt);
            ps.executeUpdate();
        }
    }

    private void event(Connection c, String woId, String from, String to, String reason) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO work_order_events (work_order_id, at, from_state, to_state, reason) VALUES (?,?,?,?,?)")) {
            ps.setString(1, woId);
            ps.setLong(2, now());
            ps.setString(3, from);
            ps.setString(4, to);
            ps.setString(5, reason == null ? "" : reason);
            ps.executeUpdate();
        }
    }

    /** 归档一条终态工单：搬当前行 → 历史表，删当前行；已在历史里则只清当前。返回是否新归档。 */
    private boolean archive(Connection c, WorkOrder wo, WorkOrderState state, long finishedAt, String reason) throws SQLException {
        boolean exists;
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM work_order_history WHERE id = ?")) {
            ps.setString(1, wo.id);
            try (ResultSet rs = ps.executeQuery()) {
                exists = rs.next();
            }
        }
        String prev = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT state FROM work_orders WHERE id = ?")) {
            ps.setString(1, wo.id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) prev = rs.getString(1);
            }
        }
        if (!exists) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO work_order_history (id, title, template, source, goal, state, failure_reason,"
                            + " created_at, updated_at, finished_at) VALUES (?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, wo.id);
                ps.setString(2, str(wo.title));
                ps.setString(3, str(wo.template));
                ps.setString(4, str(wo.source));
                ps.setString(5, wo.goal == null ? "" : wo.goal);
                ps.setString(6, state == null ? "" : state.name());
                ps.setString(7, failureReason(wo, reason));
                ps.setLong(8, wo.createdAt);
                ps.setLong(9, wo.updatedAt);
                ps.setLong(10, finishedAt);
                ps.executeUpdate();
            }
            if (wo.tasks != null) {
                for (Task t : wo.tasks) {
                    try (PreparedStatement ps = c.prepareStatement(
                            "INSERT OR REPLACE INTO work_task_history (id, work_order_id, kind, title, state, phase,"
                                    + " detail, attempts, finished_at) VALUES (?,?,?,?,?,?,?,?,?)")) {
                        ps.setString(1, t.id);
                        ps.setString(2, wo.id);
        ps.setString(3, kindText(t));
                        ps.setString(4, str(t.title));
                        ps.setString(5, t.state == null ? "" : t.state.name());
                        ps.setString(6, str(t.phase));
                        ps.setString(7, str(t.detail));
                        ps.setInt(8, t.attempts);
                        ps.setLong(9, finishedAt);
                        ps.executeUpdate();
                    }
                }
            }
            event(c, wo.id, prev, state == null ? "" : state.name(), reason);
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM work_tasks WHERE work_order_id = ?")) {
            ps.setString(1, wo.id);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM work_orders WHERE id = ?")) {
            ps.setString(1, wo.id);
            ps.executeUpdate();
        }
        return !exists;
    }

    private static String failureReason(WorkOrder wo, String reason) {
        if (reason != null && !reason.isEmpty()) return reason;
        if (wo.tasks != null) {
            for (Task t : wo.tasks) {
                if (t.blockedReason != null && !t.blockedReason.isEmpty()) return str(t.blockedReason.code)
                        + (t.blockedReason.text == null || t.blockedReason.text.isEmpty() ? "" : " · " + t.blockedReason.text);
            }
        }
        return "";
    }

    // ------------------------------------------------------------------ queries

    private List<String> activeIds(Connection c) throws SQLException {
        List<String> ids = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT id FROM work_orders")) {
            while (rs.next()) ids.add(rs.getString(1));
        }
        return ids;
    }

    /** 从当前表读回一条工单（含任务）。 */
    public WorkOrder readActive(String id) throws SQLException {
        return db.tx(c -> readActive(c, id));
    }

    private WorkOrder readActive(Connection c, String id) throws SQLException {
        WorkOrder wo = null;
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM work_orders WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    wo = new WorkOrder(id, rs.getString("title"), rs.getString("template"),
                            rs.getString("source"), true);
                    wo.goal = rs.getString("goal");
                    try {
                        wo.state = WorkOrderState.valueOf(rs.getString("state"));
                    } catch (IllegalArgumentException e) {
                        wo.state = WorkOrderState.ACTIVE;
                    }
                    wo.createdAt = rs.getLong("created_at");
                    wo.updatedAt = rs.getLong("updated_at");
                }
            }
        }
        if (wo == null) return null;
        try (PreparedStatement ps = c.prepareStatement("SELECT * FROM work_tasks WHERE work_order_id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                String kindStr = rs.getString("kind");
                TaskKind kind = TaskKind.parse(kindStr);
                Task t = new Task(rs.getString("id"), id, kind == null ? TaskKind.BUILD : kind, rs.getString("title"));
                if (kind == null && kindStr != null && !kindStr.isEmpty()) t.kindText = kindStr;
                    t.state = TaskState.parse(rs.getString("state"));
                    if (t.state == null) t.state = TaskState.QUEUED;
                    t.phase = rs.getString("phase");
                    t.priority = rs.getInt("priority");
                    t.progressDone = rs.getInt("progress_done");
                    t.progressTotal = rs.getInt("progress_total");
                    t.progressUnit = rs.getString("progress_unit");
                    String code = rs.getString("blocked_code");
                    if (code != null && !code.isEmpty()) {
                        String sh = rs.getString("blocked_shortages");
                        List<String> shortages = sh == null || sh.isEmpty() ? null : java.util.Arrays.asList(sh.split("\n"));
                        t.blockedReason = new BlockedReason(code, rs.getString("blocked_text"), shortages);
                    }
                    String dep = rs.getString("depends_on");
                    if (dep != null && !dep.isEmpty()) {
                        for (String d : dep.split(",")) if (!d.isEmpty()) t.dependsOn.add(d);
                    }
                    t.parentTaskId = rs.getString("parent_task_id");
                    t.emittedBy = rs.getString("emitted_by");
                    t.refId = rs.getString("ref_id");
                    t.detail = rs.getString("detail");
                    t.attempts = rs.getInt("attempts");
                    t.createdAt = rs.getLong("created_at");
                    t.updatedAt = rs.getLong("updated_at");
                    wo.addTask(t);
                }
            }
        }
        return wo;
    }

    public List<WorkOrder> listActive() throws SQLException {
        List<WorkOrder> out = new ArrayList<>();
        for (String id : db.tx(this::activeIds)) {
            WorkOrder wo = readActive(id);
            if (wo != null) out.add(wo);
        }
        return out;
    }

    /** 历史工单（按 finished_at 倒序），{@code limit<=0} = 全部。 */
    public List<HistoryRow> listHistory(int limit) throws SQLException {
        List<HistoryRow> out = new ArrayList<>();
        String sql = "SELECT * FROM work_order_history ORDER BY finished_at DESC" + (limit > 0 ? " LIMIT " + limit : "");
        try (Statement st = db.connection().createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) {
                HistoryRow h = new HistoryRow();
                h.id = rs.getString("id");
                h.title = rs.getString("title");
                h.template = rs.getString("template");
                h.source = rs.getString("source");
                h.goal = rs.getString("goal");
                h.state = rs.getString("state");
                h.failureReason = rs.getString("failure_reason");
                h.createdAt = rs.getLong("created_at");
                h.updatedAt = rs.getLong("updated_at");
                h.finishedAt = rs.getLong("finished_at");
                out.add(h);
            }
        }
        return out;
    }

    public static final class HistoryRow {
        public String id, title, template, source, goal, state, failureReason;
        public long createdAt, updatedAt, finishedAt;
    }
}
