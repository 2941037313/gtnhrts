package com.rtsforeman.legacy.workflow;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.storage.RtsDatabase;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 工作流定义（图 spec）的 SQLite 存储（workflow_specs 表，v2 独立于旧 workflow_definitions）。
 *
 * <p>表在第一次使用时 `CREATE TABLE IF NOT EXISTS` 自建（不依赖 RtsDatabase 的 schema 版本迁移，
 * 热部署下也能直接用）。一行 = 一条工作流定义：id、spec_json、enabled、updated_at。</p>
 */
public final class WorkflowSpecStore {
    private WorkflowSpecStore() {}

    public static final class Row {
        public String id = "";
        public String json = "";
        public boolean enabled = true;
        public long updatedAt;
    }

    private static boolean ensured;

    private static void ensure() throws Exception {
        RtsDatabase db = RtsDatabase.get();
        if (db == null) throw new IllegalStateException("RtsDatabase 未就绪");
        if (ensured) return;
        try (Statement st = db.connection().createStatement()) {
            st.executeUpdate("CREATE TABLE IF NOT EXISTS workflow_specs ("
                    + "id TEXT PRIMARY KEY, spec_json TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1,"
                    + "updated_at INTEGER NOT NULL)");
        }
        ensured = true;
    }

    /** 热部署后连接/表可能变过：强制下次重新 ensure。 */
    public static void invalidate() {
        ensured = false;
    }

    public static List<Row> listAll() {
        List<Row> out = new ArrayList<>();
        try {
            ensure();
            RtsDatabase db = RtsDatabase.get();
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "SELECT id, spec_json, enabled, updated_at FROM workflow_specs ORDER BY id");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Row r = new Row();
                    r.id = rs.getString(1);
                    r.json = rs.getString(2);
                    r.enabled = rs.getInt(3) != 0;
                    r.updatedAt = rs.getLong(4);
                    out.add(r);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[WorkflowSpecStore] listAll failed: {}", String.valueOf(t));
        }
        return out;
    }

    public static boolean save(String id, String json, boolean enabled) {
        try {
            ensure();
            RtsDatabase db = RtsDatabase.get();
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "INSERT INTO workflow_specs (id, spec_json, enabled, updated_at) VALUES (?,?,?,?) "
                            + "ON CONFLICT(id) DO UPDATE SET spec_json=excluded.spec_json,"
                            + " enabled=excluded.enabled, updated_at=excluded.updated_at")) {
                ps.setString(1, id);
                ps.setString(2, json == null ? "{}" : json);
                ps.setInt(3, enabled ? 1 : 0);
                ps.setLong(4, System.currentTimeMillis());
                ps.executeUpdate();
            }
            return true;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[WorkflowSpecStore] save failed: {}", String.valueOf(t));
            return false;
        }
    }

    public static boolean setEnabled(String id, boolean enabled) {
        try {
            ensure();
            RtsDatabase db = RtsDatabase.get();
            try (PreparedStatement ps = db.connection().prepareStatement(
                    "UPDATE workflow_specs SET enabled=?, updated_at=? WHERE id=?")) {
                ps.setInt(1, enabled ? 1 : 0);
                ps.setLong(2, System.currentTimeMillis());
                ps.setString(3, id);
                return ps.executeUpdate() > 0;
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[WorkflowSpecStore] setEnabled failed: {}", String.valueOf(t));
            return false;
        }
    }

    public static boolean delete(String id) {
        try {
            ensure();
            RtsDatabase db = RtsDatabase.get();
            try (PreparedStatement ps = db.connection().prepareStatement("DELETE FROM workflow_specs WHERE id=?")) {
                ps.setString(1, id);
                return ps.executeUpdate() > 0;
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[WorkflowSpecStore] delete failed: {}", String.valueOf(t));
            return false;
        }
    }
}
