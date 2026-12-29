package com.rtsforeman.legacy.workflow;

import com.google.gson.Gson;
import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.storage.RtsDatabase;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 工作流生成的工单（{@link WorkflowRun}，`wfrun:…`）的持久化：workflow_runs 表。
 * 每次状态变化整条 JSON 覆盖写；表自建（CREATE TABLE IF NOT EXISTS），不依赖 schema 版本。
 */
public final class WorkflowRunStore {
    private WorkflowRunStore() {}

    private static boolean ensured;

    public static void invalidate() {
        ensured = false;
    }

    private static void ensure() throws Exception {
        RtsDatabase db = RtsDatabase.get();
        if (db == null) throw new IllegalStateException("RtsDatabase 未就绪");
        if (ensured) return;
        try (Statement st = db.connection().createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS workflow_runs ("
                    + "id TEXT PRIMARY KEY, workflow_id TEXT, updated_at INTEGER NOT NULL, json TEXT NOT NULL)");
        }
        ensured = true;
    }

    public static void save(WorkflowRun run) {
        if (run == null || run.id == null || run.id.isEmpty()) return;
        try {
            ensure();
            RtsDatabase db = RtsDatabase.get();
            if (run.history == null) run.history = new java.util.ArrayList<>();
            String event = run.state + " " + run.lastError;
            if (run.history.isEmpty() || !run.history.get(run.history.size()-1).endsWith(" | " + event))
                run.history.add(java.time.Instant.now() + " | " + event);
            String json = new Gson().toJson(run); // 每次新建 Gson：热部署后不缓存旧 Field
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "INSERT INTO workflow_runs (id, workflow_id, updated_at, json) VALUES (?,?,?,?) "
                            + "ON CONFLICT(id) DO UPDATE SET workflow_id=excluded.workflow_id,"
                            + " updated_at=excluded.updated_at, json=excluded.json")) {
                ps.setString(1, run.id);
                ps.setString(2, run.workflowId == null ? "" : run.workflowId);
                ps.setLong(3, run.updatedAt > 0 ? run.updatedAt : System.currentTimeMillis());
                ps.setString(4, json);
                ps.executeUpdate();
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[WorkflowRunStore] save failed: {}", String.valueOf(t));
        }
    }

    /** 全部 run（新→旧）。加载时用；量大可后续截断。 */
    public static List<WorkflowRun> listAll() {
        List<WorkflowRun> out = new ArrayList<>();
        try {
            ensure();
            RtsDatabase db = RtsDatabase.get();
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT json FROM workflow_runs ORDER BY updated_at DESC");
                 ResultSet rs = ps.executeQuery()) {
                Gson gson = new Gson();
                while (rs.next()) {
                    try {
                        WorkflowRun r = gson.fromJson(rs.getString(1), WorkflowRun.class);
                        if (r != null && r.id != null && !r.id.isEmpty()) out.add(r);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[WorkflowRunStore] listAll failed: {}", String.valueOf(t));
        }
        return out;
    }

    public static void delete(String id) {
        try {
            ensure();
            RtsDatabase db = RtsDatabase.get();
            try (PreparedStatement ps = db.connection().prepareStatement("DELETE FROM workflow_runs WHERE id=?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
        } catch (Throwable ignored) {
        }
    }
}
