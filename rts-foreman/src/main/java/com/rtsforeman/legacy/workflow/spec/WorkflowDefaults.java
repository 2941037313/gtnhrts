package com.rtsforeman.legacy.workflow.spec;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

/**
 * 默认「燃煤锅炉看护」工作流图（id = {@code wf.coal_boiler_care}）。
 *
 * <p>用户确认的规则（设计稿 §3）：</p>
 * <ul>
 *   <li>水 &lt; 4000 mB → 补水到 8000 mB，并顺便清灰；</li>
 *   <li>煤 &lt; 48 → 补煤到 64，并顺便清灰；</li>
 *   <li>灰 &gt; 32 → 清灰；</li>
 *   <li>同一张工单内顺序：补水 → 清灰 → 补煤；</li>
 *   <li>入参 = 设备列表 [gregtech:gt.blockmachines@100, @101] + nameRegex「燃煤锅炉」（一条工作流管多台锅炉）。</li>
 * </ul>
 *
 * <p>本类只负责产出图 JSON；{@code parse(defaultSpec())} 必须校验通过（没有错误）。</p>
 */
public final class WorkflowDefaults {
    /** 默认工作流 id（编译期常量，调用方内联使用）。 */
    public static final String DEFAULT_ID = "wf.coal_boiler_care";
    /** 默认工作流名称。 */
    public static final String DEFAULT_NAME = "燃煤锅炉看护";
    /** 默认评估间隔（tick）。 */
    public static final int DEFAULT_INTERVAL_TICKS = 20;

    private WorkflowDefaults() {
    }

    /**
     * 默认图 JSON（每次调用返回全新的对象，调用方可以随意修改）。
     * 与 {@link #defaultSpecJson()} 完全等价（两个名字都提供，避免调用方猜方法名）。
     */
    public static JsonObject defaultSpec() {
        return build();
    }

    /** {@link #defaultSpec()} 的别名。 */
    public static JsonObject defaultSpecJson() {
        return build();
    }

    /**
     * 默认图 JSON 的格式化文本（中文不转义、2 空格缩进）；写默认资源 / 种子数据时可直接用。
     */
    public static String defaultSpecText() {
        Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        return gson.toJson(build());
    }

    private static JsonObject build() {
        JsonObject root = new JsonObject();
        root.addProperty("schema", WorkflowSpec.SCHEMA_VERSION);
        root.addProperty("id", DEFAULT_ID);
        root.addProperty("name", DEFAULT_NAME);
        root.addProperty("enabled", true);
        root.addProperty("intervalTicks", DEFAULT_INTERVAL_TICKS);

        // 入参：设备列表 + 名称正则（一个工作流管多台燃煤锅炉）
        JsonObject input = new JsonObject();
        input.addProperty("type", "devices");
        JsonArray deviceIds = new JsonArray();
        deviceIds.add(new JsonPrimitive("gregtech:gt.blockmachines@100"));
        deviceIds.add(new JsonPrimitive("gregtech:gt.blockmachines@101"));
        input.add("deviceIds", deviceIds);
        input.addProperty("nameRegex", "燃煤锅炉");
        root.add("input", input);

        // 节点：3 个条件 + 3 个任务
        JsonArray nodes = new JsonArray();
        nodes.add(condition("c_water", "water.mb", "<", 4000));
        nodes.add(condition("c_fuel", "fuel.count", "<", 48));
        nodes.add(condition("c_ash", "ash.count", ">", 32));

        JsonObject waterParams = new JsonObject();
        waterParams.addProperty("container", "minecraft:water_bucket");
        waterParams.addProperty("toMb", 8000);
        nodes.add(task("t_water", "FILL_WATER", waterParams));

        JsonObject ashParams = new JsonObject();
        ashParams.addProperty("slot", 3);
        nodes.add(task("t_ash", "CLEAR_ASH", ashParams));

        JsonObject fuelParams = new JsonObject();
        fuelParams.addProperty("item", "minecraft:coal");
        fuelParams.addProperty("meta", 0);
        fuelParams.addProperty("fillTo", 64);
        nodes.add(task("t_fuel", "REFUEL", fuelParams));
        root.add("nodes", nodes);

        // 边（条件 → 任务，含义：条件成立 → 任务加入本次任务列表；多条件 OR，任务只加一次）
        JsonArray edges = new JsonArray();
        edges.add(edge("c_water", "t_water")); // 水低 → 补水
        edges.add(edge("c_water", "t_ash"));   // 水低 → 顺便清灰
        edges.add(edge("c_fuel", "t_fuel"));   // 煤低 → 补煤
        edges.add(edge("c_fuel", "t_ash"));    // 煤低 → 顺便清灰
        edges.add(edge("c_ash", "t_ash"));     // 灰多 → 清灰
        root.add("edges", edges);

        // 任务优先级：补水 → 清灰 → 补煤
        JsonArray order = new JsonArray();
        order.add(new JsonPrimitive("t_water"));
        order.add(new JsonPrimitive("t_ash"));
        order.add(new JsonPrimitive("t_fuel"));
        root.add("order", order);

        return root;
    }

    private static JsonObject condition(String id, String field, String op, int value) {
        JsonObject n = new JsonObject();
        n.addProperty("id", id);
        n.addProperty("type", "condition");
        n.addProperty("field", field);
        n.addProperty("op", op);
        n.addProperty("value", value);
        return n;
    }

    private static JsonObject task(String id, String kind, JsonObject params) {
        JsonObject n = new JsonObject();
        n.addProperty("id", id);
        n.addProperty("type", "task");
        n.addProperty("kind", kind);
        n.add("params", params);
        return n;
    }

    private static JsonObject edge(String from, String to) {
        JsonObject e = new JsonObject();
        e.addProperty("from", from);
        e.addProperty("to", to);
        return e;
    }
}
