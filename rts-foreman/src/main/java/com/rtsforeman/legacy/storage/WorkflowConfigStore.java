package com.rtsforeman.legacy.storage;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.rtsforeman.legacy.task.workflow.WorkflowDefinitionRecord;
import com.rtsforeman.legacy.task.workflow.WorkflowRuleRecord;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** 工作流定义配置 / 规则配置的 SQLite 存储（schema v9 的 workflow_definitions / workflow_rules）。 */
public final class WorkflowConfigStore {
    private static final Gson GSON = new Gson();
    private final RtsDatabase db;

    public WorkflowConfigStore(RtsDatabase db) {
        this.db = db;
    }

    public List<WorkflowDefinitionRecord> listDefinitions() throws SQLException {
        List<WorkflowDefinitionRecord> out = new ArrayList<>();
        try (PreparedStatement ps = db.connection().prepareStatement(
                "SELECT id,name,template,enabled,params_json,updated_at FROM workflow_definitions ORDER BY id");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                WorkflowDefinitionRecord d = new WorkflowDefinitionRecord();
                d.id = rs.getString(1);
                d.name = rs.getString(2);
                d.template = rs.getString(3);
                d.enabled = rs.getInt(4) != 0;
                d.params = parseObject(rs.getString(5));
                d.updatedAt = rs.getLong(6);
                out.add(d);
            }
        }
        return out;
    }

    public List<WorkflowRuleRecord> listRules() throws SQLException {
        List<WorkflowRuleRecord> out = new ArrayList<>();
        try (PreparedStatement ps = db.connection().prepareStatement(
                "SELECT id,name,enabled,trigger_kind,target_kind,workflow_definition_id,updated_at"
                        + " FROM workflow_rules ORDER BY id");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                WorkflowRuleRecord r = new WorkflowRuleRecord();
                r.id = rs.getString(1);
                r.name = rs.getString(2);
                r.enabled = rs.getInt(3) != 0;
                r.triggerKind = rs.getString(4);
                r.targetKind = rs.getString(5);
                r.workflowDefinitionId = rs.getString(6);
                r.updatedAt = rs.getLong(7);
                out.add(r);
            }
        }
        return out;
    }

    public void saveDefinition(final WorkflowDefinitionRecord d) throws SQLException {
        if (d == null || d.id == null || d.id.isEmpty()) throw new SQLException("definition id is empty");
        final String json = GSON.toJson(d.params == null ? new JsonObject() : d.params);
        db.tx(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO workflow_definitions (id,name,template,enabled,params_json,updated_at)"
                            + " VALUES (?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET"
                            + " name=excluded.name, template=excluded.template, enabled=excluded.enabled,"
                            + " params_json=excluded.params_json, updated_at=excluded.updated_at")) {
                ps.setString(1, d.id);
                ps.setString(2, d.name == null ? "" : d.name);
                ps.setString(3, d.template == null ? "" : d.template);
                ps.setInt(4, d.enabled ? 1 : 0);
                ps.setString(5, json);
                ps.setLong(6, d.updatedAt);
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void saveRule(final WorkflowRuleRecord r) throws SQLException {
        if (r == null || r.id == null || r.id.isEmpty()) throw new SQLException("rule id is empty");
        db.tx(c -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO workflow_rules (id,name,enabled,trigger_kind,target_kind,"
                            + "workflow_definition_id,updated_at) VALUES (?,?,?,?,?,?,?)"
                            + " ON CONFLICT(id) DO UPDATE SET name=excluded.name, enabled=excluded.enabled,"
                            + " trigger_kind=excluded.trigger_kind, target_kind=excluded.target_kind,"
                            + " workflow_definition_id=excluded.workflow_definition_id, updated_at=excluded.updated_at")) {
                ps.setString(1, r.id);
                ps.setString(2, r.name == null ? "" : r.name);
                ps.setInt(3, r.enabled ? 1 : 0);
                ps.setString(4, r.triggerKind == null ? "" : r.triggerKind);
                ps.setString(5, r.targetKind == null ? "" : r.targetKind);
                ps.setString(6, r.workflowDefinitionId == null ? "" : r.workflowDefinitionId);
                ps.setLong(7, r.updatedAt);
                ps.executeUpdate();
            }
            return null;
        });
    }

    private static JsonObject parseObject(String json) {
        try {
            if (json == null || json.isEmpty()) return new JsonObject();
            com.google.gson.JsonElement e = GSON.fromJson(json, com.google.gson.JsonElement.class);
            return e != null && e.isJsonObject() ? e.getAsJsonObject() : new JsonObject();
        } catch (RuntimeException e) {
            return new JsonObject();
        }
    }
}
