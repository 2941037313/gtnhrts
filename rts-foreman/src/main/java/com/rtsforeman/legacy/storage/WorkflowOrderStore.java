package com.rtsforeman.legacy.storage;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.rtsforeman.legacy.task.workflow.WorkflowOrderRecord;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * 工作流型工单的 SQLite 存储（schema v8 的 workflow_orders 表）。
 *
 * <p>与 TaskHub 的只读 WorkOrderStore 分开：这里是工作流运行时的权威记录，
 * 每条记录以完整 JSON 保存参数、节点运行态和最近任务；WorkOrderStore 仍只负责
 * 「当前 / 历史」的统一工单镜像。工作流结束（目标被拆）后本表删行，快照里自然消失，
 * WorkOrderStore 下一次 sync 会把它归档成 STOPPED。</p>
 */
public final class WorkflowOrderStore {
    // 不缓存 Gson 的反射字段表：热部署后类定义会被替换，旧 Gson 缓存的 Field 会变成
    // “Can not get field ... on ...”而写库失败。每次新建 Gson，按当前类定义反射。
    private static Gson gson() { return new Gson(); }
    private static final String ACTIVE_STATES = "('ACTIVE','PAUSED','DEGRADED','BROKEN')";

    private final RtsDatabase db;

    public WorkflowOrderStore(RtsDatabase db) {
        this.db = db;
    }

    public RtsDatabase database() {
        return db;
    }

    /** 所有世界的非终态工作流（给工单快照用；不因当前世界不同而让另一世界的工单被归档）。 */
    public List<WorkflowOrderRecord> listAllActive() throws SQLException {
        try (PreparedStatement ps = db.connection().prepareStatement(
                "SELECT json FROM workflow_orders WHERE state IN " + ACTIVE_STATES + " ORDER BY updated_at, id");
             ResultSet rs = ps.executeQuery()) {
            return readAll(rs);
        }
    }

    /** 当前世界、当前维度的非终态工作流（给运行时加载用）。 */
    public List<WorkflowOrderRecord> listForWorld(String worldKey, int dim) throws SQLException {
        try (PreparedStatement ps = db.connection().prepareStatement(
                "SELECT json FROM workflow_orders WHERE world_key = ? AND dim = ? AND state IN "
                        + ACTIVE_STATES + " ORDER BY updated_at, id")) {
            ps.setString(1, worldKey == null ? "" : worldKey);
            ps.setInt(2, dim);
            try (ResultSet rs = ps.executeQuery()) {
                return readAll(rs);
            }
        }
    }

    private static List<WorkflowOrderRecord> readAll(ResultSet rs) throws SQLException {
        List<WorkflowOrderRecord> out = new ArrayList<>();
        while (rs.next()) {
            String json = rs.getString(1);
            try {
                WorkflowOrderRecord r = gson().fromJson(json, WorkflowOrderRecord.class);
                if (r != null && r.id != null && !r.id.isEmpty()) out.add(r);
            } catch (JsonSyntaxException e) {
                throw new SQLException("损坏的工作流工单 JSON: " + e.getMessage(), e);
            }
        }
        return out;
    }

    /** 按记录当前 state/updatedAt 覆盖写入；记录状态为终态时等价于删除。 */
    public void upsert(final WorkflowOrderRecord r) throws SQLException {
        if (r == null || r.id == null || r.id.isEmpty()) throw new SQLException("workflow id is empty");
        if (r.state != null && r.state.isTerminal()) {
            delete(r.id);
            return;
        }
        final String json = gson().toJson(r);
        final String state = r.state == null ? "ACTIVE" : r.state.name();
        db.tx(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO workflow_orders (id, world_key, dim, state, updated_at, json)"
                            + " VALUES (?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET"
                            + " world_key=excluded.world_key, dim=excluded.dim, state=excluded.state,"
                            + " updated_at=excluded.updated_at, json=excluded.json")) {
                ps.setString(1, r.id);
                ps.setString(2, r.worldKey == null ? "" : r.worldKey);
                ps.setInt(3, r.dim);
                ps.setString(4, state);
                ps.setLong(5, r.updatedAt);
                ps.setString(6, json);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public boolean delete(String id) throws SQLException {
        if (id == null || id.isEmpty()) return false;
        return db.tx(c -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM workflow_orders WHERE id = ?")) {
                ps.setString(1, id);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public int countActive() throws SQLException {
        try (PreparedStatement ps = db.connection().prepareStatement(
                "SELECT COUNT(*) FROM workflow_orders WHERE state IN " + ACTIVE_STATES);
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }
}
