package com.rtsforeman.legacy.workflow.spec;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.ArrayList;
import java.util.List;

/**
 * 工作流图 spec 的内存模型（纯 Java，无 Minecraft 依赖）。
 *
 * <p>JSON 形状见 {@code docs/2026-12-24-workflow-graph-orchestration.md} §4.1 与 lead 的契约：
 * 条件节点与任务节点在 JSON 里统一放在 {@code nodes} 数组，本类按类型拆成
 * {@link #conditions} / {@link #tasks} 两个列表，{@link #toJson()} 再合并回 {@code nodes}。</p>
 *
 * <p>约定：</p>
 * <ul>
 *   <li>{@link #order} 是任务优先级（task id 顺序），命中多个任务时按它排序生成工单；</li>
 *   <li>{@link #raw} 是解析时的原始 JSON（深拷贝），供回显 / 保存用（保留未知的顶层 key）；</li>
 *   <li>{@link #toJson()} 只输出规范字段，形状固定为
 *       {@code {schema,id,name,enabled,intervalTicks,input,nodes,edges,order}}。</li>
 * </ul>
 */
public final class WorkflowSpec {
    /** 目前唯一支持的图 JSON schema 版本。 */
    public static final int SCHEMA_VERSION = 1;

    public String id = "", name = "";
    public boolean enabled = true;
    public int intervalTicks = 20;
    public Input input = new Input();
    public List<Cond> conditions = new ArrayList<>();
    public List<TaskDef> tasks = new ArrayList<>();
    public List<Edge> edges = new ArrayList<>();
    /** task id 顺序（优先级）。解析时缺省 = nodes 里 task 的出现顺序。 */
    public List<String> order = new ArrayList<>();
    /** 解析时的原始 JSON（深拷贝；回显 / 保存用，可能包含未知顶层 key）。 */
    public JsonObject raw = new JsonObject();

    public WorkflowSpec() {
    }

    /**
     * 入参（目标选择器）。
     * <ul>
     *   <li>{@code type = "devices"}：{@link #deviceIds} + {@link #nameRegex}（至少一个非空，同时给则取「且」）；</li>
     *   <li>{@code type = "single"}：{@link #dim} / {@link #x} / {@link #y} / {@link #z} 单机坐标。</li>
     * </ul>
     */
    public static final class Input {
        public String type = "devices";
        public List<String> deviceIds = new ArrayList<>();
        public String nameRegex = "";
        public int dim = 0, x = 0, y = 0, z = 0;
    }

    /** 判断条件节点：{@code field op value}，例如 {@code water.mb < 4000}。 */
    public static final class Cond {
        public String id = "", field = "", op = "";
        public double value;
    }

    /** 任务节点：{@code kind} + {@code params}；params 已由解析器补齐可选参数的默认值。 */
    public static final class TaskDef {
        public String id = "", kind = "";
        public JsonObject params = new JsonObject();
    }

    /** 边：{@code from}（condition 节点 id）→ {@code to}（task 节点 id）。 */
    public static final class Edge {
        public String from = "", to = "";
    }

    /**
     * 输出规范图 JSON：
     * {@code {schema:1,id,name,enabled,intervalTicks,input,nodes:[condition...,task...],edges,order}}。
     *
     * <p>nodes 里 condition 在前、task 在后；condition 为 {@code {id,type:"condition",field,op,value}}，
     * task 为 {@code {id,type:"task",kind,params:{...}}}（参数统一在 params 对象里）。
     * devices 的 input 输出 {@code deviceIds/nameRegex}，single 的 input 输出 {@code dim/x/y/z}。
     * 本方法不抛异常：字段为 null 时按空值 / 空对象输出。</p>
     */
    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("schema", SCHEMA_VERSION);
        root.addProperty("id", id == null ? "" : id);
        root.addProperty("name", name == null ? "" : name);
        root.addProperty("enabled", enabled);
        root.addProperty("intervalTicks", intervalTicks);

        root.add("input", inputToJson());

        JsonArray nodeArr = new JsonArray();
        if (conditions != null) {
            for (Cond c : conditions) {
                if (c == null) continue;
                JsonObject n = new JsonObject();
                n.addProperty("id", c.id == null ? "" : c.id);
                n.addProperty("type", "condition");
                n.addProperty("field", c.field == null ? "" : c.field);
                n.addProperty("op", c.op == null ? "" : c.op);
                addNumber(n, "value", c.value);
                nodeArr.add(n);
            }
        }
        if (tasks != null) {
            for (TaskDef t : tasks) {
                if (t == null) continue;
                JsonObject n = new JsonObject();
                n.addProperty("id", t.id == null ? "" : t.id);
                n.addProperty("type", "task");
                n.addProperty("kind", t.kind == null ? "" : t.kind);
                n.add("params", t.params == null ? new JsonObject() : copyObject(t.params));
                nodeArr.add(n);
            }
        }
        root.add("nodes", nodeArr);

        JsonArray edgeArr = new JsonArray();
        if (edges != null) {
            for (Edge e : edges) {
                if (e == null) continue;
                JsonObject o = new JsonObject();
                o.addProperty("from", e.from == null ? "" : e.from);
                o.addProperty("to", e.to == null ? "" : e.to);
                edgeArr.add(o);
            }
        }
        root.add("edges", edgeArr);

        JsonArray orderArr = new JsonArray();
        if (order != null) {
            for (String taskId : order) {
                if (taskId != null) orderArr.add(new JsonPrimitive(taskId));
            }
        }
        root.add("order", orderArr);
        return root;
    }

    private JsonObject inputToJson() {
        Input in = input == null ? new Input() : input;
        JsonObject out = new JsonObject();
        String type = in.type == null ? "devices" : in.type;
        out.addProperty("type", type);
        if ("single".equals(type)) {
            // 单机：只输出坐标；devices 模式残留的 deviceIds/nameRegex 不输出。
            out.addProperty("dim", in.dim);
            out.addProperty("x", in.x);
            out.addProperty("y", in.y);
            out.addProperty("z", in.z);
        } else {
            // 设备列表 + 正则：两个都输出（可空）；single 模式残留的 dim/x/y/z 不输出。
            JsonArray ids = new JsonArray();
            if (in.deviceIds != null) {
                for (String s : in.deviceIds) {
                    if (s != null) ids.add(new JsonPrimitive(s));
                }
            }
            out.add("deviceIds", ids);
            out.addProperty("nameRegex", in.nameRegex == null ? "" : in.nameRegex);
        }
        return out;
    }

    /**
     * 写数字：整数值输出成 {@code 4000} 而不是 {@code 4000.0}（Gson 的 double 会带小数点），
     * 非整数保留小数；非有限值（NaN / Infinity）不会写进合法 JSON，降级为 0。
     */
    private static void addNumber(JsonObject target, String key, double value) {
        if (Double.isFinite(value)) {
            if (value == Math.rint(value) && Math.abs(value) <= 9_007_199_254_740_992d) {
                target.addProperty(key, (long) value);
            } else {
                target.addProperty(key, value);
            }
        } else {
            target.addProperty(key, 0);
        }
    }

    // ------------------------------------------------------------------ Gson 2.2.4 兼容的深拷贝
    // 工程编译 classpath 是 Gson 2.2.4：JsonObject/JsonElement 的 deepCopy() 是包内可见，不能直接调。
    // 用「序列化成 JSON 文本再解析回来」做深拷贝；包内共用（WorkflowSpecParser 也调这里）。

    /** 深拷贝一个 JsonObject；null / 非对象 / 拷贝失败时返回空对象（不抛异常）。 */
    static JsonObject copyObject(JsonObject src) {
        if (src == null) return new JsonObject();
        JsonElement copy = copyElement(src);
        return copy != null && copy.isJsonObject() ? copy.getAsJsonObject() : new JsonObject();
    }

    /** 深拷贝一个 JsonElement；null 返回 JsonNull；拷贝失败返回 JsonNull（不抛异常）。 */
    static JsonElement copyElement(JsonElement src) {
        if (src == null) return JsonNull.INSTANCE;
        try {
            JsonElement copy = new JsonParser().parse(src.toString());
            return copy == null ? JsonNull.INSTANCE : copy;
        } catch (RuntimeException e) {
            return JsonNull.INSTANCE;
        }
    }

    /**
     * Gson 2.2.4 的 deepCopy() 不可见：parse(toString) 深拷贝。
     * null → null；拷贝失败 → JsonNull（不抛异常）。{@link #copyElement(JsonElement)} 的公开别名，
     * 供 WorkflowSpecParser 等包内 / 包外调用。
     */
    public static JsonElement copyJson(JsonElement e) {
        return e == null ? null : copyElement(e);
    }
}
