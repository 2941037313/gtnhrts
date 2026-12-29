package com.rtsforeman.legacy.workflow.spec;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 工作流图元数据注册表（纯 Java，无 Minecraft 依赖）：字段、算子、任务 kind 及参数 schema。
 * 给解析器校验用，也给图编辑器下拉 / 参数表单用（{@code autobuild_workflow_meta}）。
 *
 * <p>这里所有 {@code fields()/ops()/tasks()/task(kind)} 每次都返回新对象 / 新列表，
 * 不做 static 缓存：调用方可以随意修改拿到的列表；热部署重定义类时也不会遇到
 * 「static final 字段没重新初始化」的问题。</p>
 *
 * <p>任务参数默认值（与用户确认的锅炉默认图一致）：</p>
 * <ul>
 *   <li>FILL_WATER：container={@code minecraft:water_bucket}、toMb=8000；</li>
 *   <li>CLEAR_ASH：slot=3；</li>
 *   <li>REFUEL：item={@code minecraft:coal}、meta=0、fillTo=64。</li>
 * </ul>
 */
public final class WorkflowMeta {
    private WorkflowMeta() {
    }

    /** 条件字段：key（如 water.mb）/ 中文 label / 单位 unit / 值类型 type（目前均为 number）。 */
    public static final class Field {
        public String key, label, unit, type;

        public Field() {
        }

        public Field(String key, String label, String unit, String type) {
            this.key = key;
            this.label = label;
            this.unit = unit;
            this.type = type;
        }
    }

    /** 比较算子：op（如 "<"）/ 中文 label（如「小于」）。 */
    public static final class Op {
        public String op, label;

        public Op() {
        }

        public Op(String op, String label) {
            this.op = op;
            this.label = label;
        }
    }

    /**
     * 任务参数定义：key / 中文 label / type（"number" 或 "string"）/ 默认值 defaultValue。
     *
     * <p>注意：JSON 契约（{@code autobuild_workflow_meta}）里这个键叫 {@code default}；
     * Java 的 {@code default} 是关键字不能当字段名，所以模型字段名是 {@link #defaultValue}，
     * 由 {@link WorkflowMeta#toJson()} 负责输出成 {@code "default"}。</p>
     */
    public static final class Param {
        public String key, label, type;
        public Object defaultValue;

        public Param() {
        }

        public Param(String key, String label, String type, Object defaultValue) {
            this.key = key;
            this.label = label;
            this.type = type;
            this.defaultValue = defaultValue;
        }

        /** JSON 契约里叫 default；这里给个别名 getter，方便直接取默认值。 */
        public Object getDefault() {
            return defaultValue;
        }
    }

    /** 任务定义：kind（如 FILL_WATER）/ 中文 label（如「补水」）/ 参数列表。 */
    public static final class TaskDefMeta {
        public String kind, label;
        public List<Param> params;

        public TaskDefMeta() {
            this.params = new ArrayList<>();
        }

        public TaskDefMeta(String kind, String label, List<Param> params) {
            this.kind = kind;
            this.label = label;
            this.params = params == null ? new ArrayList<>() : params;
        }

        /** 按 key 找参数定义；找不到返回 null。 */
        public Param param(String key) {
            if (key == null || params == null) return null;
            for (Param p : params) {
                if (p != null && key.equals(p.key)) return p;
            }
            return null;
        }
    }

    /**
     * 条件字段注册表（6 个）：water.mb / water.capacityMb / fuel.count / ash.count / temperature / dryBoil。
     * 每次调用返回新的可变列表。
     */
    public static List<Field> fields() {
        List<Field> out = new ArrayList<>();
        out.add(new Field("water.mb", "水量", "mB", "number"));
        out.add(new Field("water.capacityMb", "水容量", "mB", "number"));
        out.add(new Field("fuel.count", "燃料数量", "个", "number"));
        out.add(new Field("ash.count", "灰烬数量", "个", "number"));
        out.add(new Field("temperature", "温度", "°C", "number"));
        out.add(new Field("dryBoil", "干烧标记", "0/1", "number"));
        return out;
    }

    /** 比较算子注册表（6 个）：== != < <= > >=，带中文 label。每次调用返回新的可变列表。 */
    public static List<Op> ops() {
        List<Op> out = new ArrayList<>();
        out.add(new Op("==", "等于"));
        out.add(new Op("!=", "不等于"));
        out.add(new Op("<", "小于"));
        out.add(new Op("<=", "小于等于"));
        out.add(new Op(">", "大于"));
        out.add(new Op(">=", "大于等于"));
        return out;
    }

    /** 任务注册表（3 个）：FILL_WATER / CLEAR_ASH / REFUEL。每次调用返回新的可变列表。 */
    public static List<TaskDefMeta> tasks() {
        List<TaskDefMeta> out = new ArrayList<>();
        out.add(fillWater());
        out.add(clearAsh());
        out.add(refuel());
        return out;
    }

    /** 字段 key 是否在注册表里；null / 未知返回 false。 */
    public static boolean isField(String key) {
        if (key == null) return false;
        return switch (key) {
            case "water.mb", "water.capacityMb", "fuel.count", "ash.count", "temperature", "dryBoil" -> true;
            default -> false;
        };
    }

    /** 算子是否合法；null / 未知返回 false。 */
    public static boolean isOp(String op) {
        if (op == null) return false;
        return switch (op) {
            case "==", "!=", "<", "<=", ">", ">=" -> true;
            default -> false;
        };
    }

    /**
     * 按 kind 取任务定义；未知 kind（或 null）返回 null。
     * 返回的是新对象，可随意修改。
     */
    public static TaskDefMeta task(String kind) {
        if (kind == null) return null;
        return switch (kind) {
            case "FILL_WATER" -> fillWater();
            case "CLEAR_ASH" -> clearAsh();
            case "REFUEL" -> refuel();
            default -> null;
        };
    }

    /** 按 key 取字段定义；未知返回 null。 */
    public static Field field(String key) {
        if (key == null) return null;
        for (Field f : fields()) {
            if (key.equals(f.key)) return f;
        }
        return null;
    }

    /** 按 op 取算子定义；未知返回 null。 */
    public static Op op(String op) {
        if (op == null) return null;
        for (Op o : ops()) {
            if (op.equals(o.op)) return o;
        }
        return null;
    }

    /**
     * 图编辑器 / {@code autobuild_workflow_meta} 用的元数据 JSON：
     * <pre>
     * {
     *   "fields": [{ "key": "water.mb", "label": "水量", "unit": "mB", "type": "number" }, ...],
     *   "ops":    [{ "op": "==", "label": "等于" }, ...],
     *   "tasks":  [{ "kind": "FILL_WATER", "label": "补水",
     *                "params": [{ "key": "container", "label": "水容器", "type": "string",
     *                             "default": "minecraft:water_bucket" }, ...] }, ...]
     * }
     * </pre>
     * 参数默认值的 JSON 键是 {@code "default"}（前端契约；Java 字段名是 defaultValue）。
     */
    public static JsonObject toJson() {
        JsonObject root = new JsonObject();

        JsonArray fieldArr = new JsonArray();
        for (Field f : fields()) {
            JsonObject o = new JsonObject();
            o.addProperty("key", f.key);
            o.addProperty("label", f.label);
            o.addProperty("unit", f.unit);
            o.addProperty("type", f.type);
            fieldArr.add(o);
        }
        root.add("fields", fieldArr);

        JsonArray opArr = new JsonArray();
        for (Op op : ops()) {
            JsonObject o = new JsonObject();
            o.addProperty("op", op.op);
            o.addProperty("label", op.label);
            opArr.add(o);
        }
        root.add("ops", opArr);

        JsonArray taskArr = new JsonArray();
        for (TaskDefMeta t : tasks()) {
            JsonObject to = new JsonObject();
            to.addProperty("kind", t.kind);
            to.addProperty("label", t.label);
            JsonArray paramArr = new JsonArray();
            for (Param p : t.params) {
                JsonObject po = new JsonObject();
                po.addProperty("key", p.key);
                po.addProperty("label", p.label);
                po.addProperty("type", p.type);
                addDefault(po, p.defaultValue);
                paramArr.add(po);
            }
            to.add("params", paramArr);
            taskArr.add(to);
        }
        root.add("tasks", taskArr);
        return root;
    }

    private static void addDefault(JsonObject target, Object value) {
        if (value == null) {
            target.add("default", JsonNull.INSTANCE);
        } else if (value instanceof Number) {
            target.addProperty("default", (Number) value);
        } else if (value instanceof Boolean) {
            target.addProperty("default", (Boolean) value);
        } else {
            target.addProperty("default", String.valueOf(value));
        }
    }

    private static TaskDefMeta fillWater() {
        List<Param> params = new ArrayList<>();
        params.add(new Param("container", "水容器", "string", "minecraft:water_bucket"));
        params.add(new Param("toMb", "目标水量 (mB)", "number", 8000));
        return new TaskDefMeta("FILL_WATER", "补水", params);
    }

    private static TaskDefMeta clearAsh() {
        List<Param> params = new ArrayList<>();
        params.add(new Param("slot", "灰烬槽位 (0-3)", "number", 3));
        return new TaskDefMeta("CLEAR_ASH", "清灰", params);
    }

    private static TaskDefMeta refuel() {
        List<Param> params = new ArrayList<>();
        params.add(new Param("item", "燃料物品", "string", "minecraft:coal"));
        params.add(new Param("meta", "燃料 meta", "number", 0));
        params.add(new Param("fillTo", "补到数量 (个)", "number", 64));
        return new TaskDefMeta("REFUEL", "补煤", params);
    }
}
