package com.rtsforeman.legacy.workflow.spec;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 工作流图 spec 解析器：把设计稿 §4.1 的图 JSON 解析成 {@link WorkflowSpec} 并做严格校验。
 *
 * <p>契约（与 lead / 图编辑器对齐）：</p>
 * <pre>
 * {
 *   "schema": 1, "id": "wf.coal_boiler_care", "name": "燃煤锅炉看护",
 *   "enabled": true, "intervalTicks": 20,
 *   "input": { "type": "devices", "deviceIds": ["..."], "nameRegex": "燃煤锅炉" },  // 或 {"type":"single","dim":0,"x":..,"y":..,"z":..}
 *   "nodes": [
 *     { "id": "c_water", "type": "condition", "field": "water.mb", "op": "<", "value": 4000 },
 *     { "id": "t_water", "type": "task", "kind": "FILL_WATER", "params": { "container": "...", "toMb": 8000 } }
 *   ],
 *   "edges": [ { "from": "c_water", "to": "t_water" } ],
 *   "order": ["t_water", "t_ash", "t_fuel"]
 * }
 * </pre>
 *
 * <p>校验规则摘要（错误全部带 path，永不抛异常）：</p>
 * <ul>
 *   <li>schema 必须为 1；id / name 非空；intervalTicks 为 1..2000 的整数；enabled 可省略（默认 true）；</li>
 *   <li>input：type ∈ devices|single；devices 的 deviceIds（字符串数组，可空）+ nameRegex（可空）至少一个非空，
 *       nameRegex 必须能 {@link Pattern#compile}；single 的 dim/x/y/z 为整数（dim 可省略 = 0，x/y/z 必填）；</li>
 *   <li>nodes：id 非空且唯一；type ∈ condition|task；condition 的 field 在字段注册表、op 在算子注册表、value 是数字；
 *       task 的 kind 在任务注册表、params 是对象且参数类型 / 取值范围 / 未知参数都校验；</li>
 *   <li>edges：from/to 必须是已存在节点；只允许 condition → task；不能自环、不能重复；</li>
 *   <li>至少 1 个 condition、1 个 task；每个 condition 至少一条出边（「条件没有任务」），每个 task 至少一条入边（「任务没有条件」）；</li>
 *   <li>order：可省略（缺省 = nodes 里 task 的顺序）；给定时必须是 task id 列表、不重复、覆盖全部 task、不能有未知 id；</li>
 *   <li>未知顶层 key 宽松忽略（保留在 {@link WorkflowSpec#raw}）；未知 node 字段 / 未知 input 字段 / 未知边字段报错。</li>
 * </ul>
 *
 * <p>兼容取舍：</p>
 * <ul>
 *   <li>task 节点的规范形状是 {@code {id,type,kind,params:{...}}}；为兼容设计稿 §4.1 的扁平示例，
 *       当 {@code params} 缺失 / 为 null 时，把节点顶层除 id/type/kind 外的键当作 params 处理
 *       （校验 / 缺省补全后写入 {@code TaskDef.params}，错误 path 仍用 {@code nodes[i].params.*}）。
 *       一旦提供了 params 对象，则以 params 为准，顶层多余的键报「未知节点字段」。</li>
 *   <li>params 里可选参数的缺省值由解析器补全：CLEAR_ASH.slot=3、REFUEL.meta=0。</li>
 *   <li>devices 模式下 input 里的 dim/x/y/z 被忽略；single 模式下 deviceIds/nameRegex 被忽略（容忍编辑器回传）。</li>
 *   <li>JSON null 视同缺失（必填项报缺失；可选参数用默认值）。</li>
 * </ul>
 */
public final class WorkflowSpecParser {
    private WorkflowSpecParser() {
    }

    // ====================================================================== 对外入口

    /**
     * 解析 JSON 文本。永不抛异常：JSON 语法错误 / 顶层不是对象时返回 spec=null + 一条 path 为 {@code $} 的错误。
     */
    public static WorkflowParseResult parseText(String json) {
        if (json == null || json.trim().isEmpty()) {
            WorkflowParseResult result = new WorkflowParseResult();
            result.errors.add("$: JSON 文本为空");
            return result;
        }
        JsonElement root;
        try {
            root = new JsonParser().parse(json);
        } catch (RuntimeException | StackOverflowError e) {
            WorkflowParseResult result = new WorkflowParseResult();
            result.errors.add("$: JSON 解析失败: " + oneLine(e.getMessage()));
            return result;
        }
        if (root == null || root.isJsonNull()) {
            WorkflowParseResult result = new WorkflowParseResult();
            result.errors.add("$: JSON 顶层不能为 null");
            return result;
        }
        if (!root.isJsonObject()) {
            WorkflowParseResult result = new WorkflowParseResult();
            result.errors.add("$: JSON 顶层必须是对象");
            return result;
        }
        return parse(root.getAsJsonObject());
    }

    /**
     * 解析图 JSON 对象。永不抛异常；尽量给出部分模型（{@code result.spec}），错误在 {@code result.errors}。
     * {@code spec.raw} 会保存传入 JSON 的深拷贝（回显 / 保存用）；传入对象本身不会被修改。
     */
    public static WorkflowParseResult parse(JsonObject json) {
        WorkflowParseResult result = new WorkflowParseResult();
        if (json == null) {
            result.errors.add("$: spec 不能为空（null）");
            return result;
        }
        WorkflowSpec spec = new WorkflowSpec();
        result.spec = spec;
        try {
            spec.raw = WorkflowSpec.copyJson(json).getAsJsonObject();
        } catch (RuntimeException | StackOverflowError e) {
            // 深拷贝失败（极端深嵌套等）不应影响校验；raw 退化成空对象。
            spec.raw = new JsonObject();
        }
        try {
            Ctx ctx = new Ctx(spec, result);
            parseHeader(json, spec, result);
            parseInput(json, spec, result);
            parseNodes(json, ctx);
            parseEdges(json, ctx);
            parseOrder(json, ctx);
        } catch (RuntimeException | StackOverflowError e) {
            // 兜底：任何意外都变成一条错误，不让异常炸到调用方 / 运行时。
            result.errors.add("$: 解析异常: " + oneLine(e.getMessage()));
        }
        return result;
    }

    // ====================================================================== 顶层字段

    /** schema / id / name / enabled / intervalTicks；未知顶层 key 故意不报错。 */
    private static void parseHeader(JsonObject json, WorkflowSpec spec, WorkflowParseResult result) {
        // schema：必须存在且等于 1
        JsonElement schemaEl = json.get("schema");
        if (schemaEl == null || schemaEl.isJsonNull()) {
            err(result, "schema", "缺少 schema，必须为 1");
        } else {
            Double v = asNumber(schemaEl);
            if (v == null) {
                err(result, "schema", "必须为数字 1");
            } else if (v != 1.0d) {
                err(result, "schema", "不支持的 schema 版本 " + numberText(v) + "（当前只支持 1）");
            }
        }

        // id：必填非空字符串
        JsonElement idEl = json.get("id");
        if (idEl == null || idEl.isJsonNull()) {
            err(result, "id", "不能为空");
        } else if (!isString(idEl)) {
            err(result, "id", "必须是字符串");
        } else {
            String id = idEl.getAsString();
            if (id.trim().isEmpty()) err(result, "id", "不能为空");
            else spec.id = id;
        }

        // name：必填非空字符串（空报错）
        JsonElement nameEl = json.get("name");
        if (nameEl == null || nameEl.isJsonNull()) {
            err(result, "name", "不能为空");
        } else if (!isString(nameEl)) {
            err(result, "name", "必须是字符串");
        } else {
            String name = nameEl.getAsString();
            if (name.trim().isEmpty()) err(result, "name", "不能为空");
            else spec.name = name;
        }

        // enabled：可选布尔，缺省 / null = true
        JsonElement enabledEl = json.get("enabled");
        if (enabledEl != null && !enabledEl.isJsonNull()) {
            if (enabledEl.isJsonPrimitive() && enabledEl.getAsJsonPrimitive().isBoolean()) {
                spec.enabled = enabledEl.getAsBoolean();
            } else {
                err(result, "enabled", "必须是布尔值 true / false");
            }
        }

        // intervalTicks：必填，1..2000 的整数
        JsonElement ticksEl = json.get("intervalTicks");
        if (ticksEl == null || ticksEl.isJsonNull()) {
            err(result, "intervalTicks", "缺少 intervalTicks（必须是 1..2000 的整数）");
        } else {
            Integer ticks = asInt(ticksEl);
            if (ticks == null) {
                err(result, "intervalTicks", "必须是 1..2000 的整数");
            } else {
                // 即使超范围也存下来，便于编辑器回显（valid 不会通过）。
                spec.intervalTicks = ticks;
                if (ticks <= 0 || ticks > 2000) {
                    err(result, "intervalTicks", "必须在 1..2000 之间（实际 " + ticks + "）");
                }
            }
        }
    }

    // ====================================================================== input

    /**
     * input 解析。未知 input 字段报错；devices 忽略 dim/x/y/z，single 忽略 deviceIds/nameRegex。
     */
    private static void parseInput(JsonObject json, WorkflowSpec spec, WorkflowParseResult result) {
        JsonElement inputEl = json.get("input");
        if (inputEl == null || inputEl.isJsonNull()) {
            err(result, "input", "缺少 input 对象");
            return;
        }
        if (!inputEl.isJsonObject()) {
            err(result, "input", "必须是对象");
            return;
        }
        JsonObject input = inputEl.getAsJsonObject();

        // 未知键报错（两种模式的字段都允许出现，按 type 忽略另一种模式的字段）。
        Set<String> allowed = Set.of("type", "deviceIds", "nameRegex", "dim", "x", "y", "z");
        for (String key : keys(input)) {
            if (!allowed.contains(key)) {
                err(result, "input." + key, "未知 input 字段（只允许 type/deviceIds/nameRegex/dim/x/y/z）");
            }
        }

        // type：必须是 devices 或 single
        String type = null;
        JsonElement typeEl = input.get("type");
        if (typeEl == null || typeEl.isJsonNull()) {
            err(result, "input.type", "缺少类型（devices 或 single）");
        } else if (!isString(typeEl)) {
            err(result, "input.type", "必须是字符串 devices 或 single");
        } else {
            String t = typeEl.getAsString();
            if ("devices".equals(t) || "single".equals(t)) type = t;
            else err(result, "input.type", "必须是 devices 或 single（实际 \"" + t + "\"）");
        }
        if (type == null) return;
        spec.input.type = type;

        if ("devices".equals(type)) parseDevicesInput(input, spec, result);
        else parseSingleInput(input, spec, result);
    }

    /** devices：deviceIds（字符串数组，可空）+ nameRegex（可空）至少一个非空；nameRegex 必须可编译。 */
    private static void parseDevicesInput(JsonObject input, WorkflowSpec spec, WorkflowParseResult result) {
        boolean selectorSeen = false;      // 是否给过任一选择器字段（含空数组 / 空串 / 类型错误）
        boolean selectorUsable = false;    // 是否有可用的非空选择器
        boolean selectorMalformed = false; // 选择器字段有格式错误（此时不再叠加「至少一个」的重复报错）

        // deviceIds：字符串数组（可空）
        JsonElement idsEl = input.get("deviceIds");
        if (idsEl != null && !idsEl.isJsonNull()) {
            selectorSeen = true;
            if (!idsEl.isJsonArray()) {
                err(result, "input.deviceIds", "必须是字符串数组");
                selectorMalformed = true;
            } else {
                JsonArray arr = idsEl.getAsJsonArray();
                for (int i = 0; i < arr.size(); i++) {
                    String path = "input.deviceIds[" + i + "]";
                    JsonElement e = arr.get(i);
                    if (e == null || e.isJsonNull() || !isString(e)) {
                        err(result, path, "必须是非空字符串");
                        selectorMalformed = true;
                        continue;
                    }
                    String deviceId = e.getAsString();
                    if (deviceId.trim().isEmpty()) {
                        err(result, path, "必须是非空字符串");
                        selectorMalformed = true;
                        continue;
                    }
                    spec.input.deviceIds.add(deviceId);
                    selectorUsable = true;
                }
            }
        }

        // nameRegex：字符串（可空）；非空时必须能编译
        JsonElement regexEl = input.get("nameRegex");
        if (regexEl != null && !regexEl.isJsonNull()) {
            selectorSeen = true;
            if (!isString(regexEl)) {
                err(result, "input.nameRegex", "必须是字符串");
                selectorMalformed = true;
            } else {
                String regex = regexEl.getAsString();
                spec.input.nameRegex = regex;
                if (!regex.trim().isEmpty()) {
                    selectorUsable = true;
                    try {
                        Pattern.compile(regex);
                    } catch (PatternSyntaxException e) {
                        err(result, "input.nameRegex", "正则无法编译: " + oneLine(e.getDescription())
                                + "（位置 " + e.getIndex() + "）");
                    }
                }
            }
        }

        // 至少一个非空选择器；若选择器字段本身格式有错，只报格式错，避免重复噪音。
        if (!selectorSeen) {
            err(result, "input", "devices 至少需要 deviceIds 或 nameRegex 之一（不能都为空）");
        } else if (!selectorUsable && !selectorMalformed) {
            err(result, "input", "devices 至少需要 deviceIds 或 nameRegex 之一（不能都为空）");
        }
    }

    /** single：dim/x/y/z 必须是整数；x/y/z 必填，dim 可省略（默认 0 = 主世界）。 */
    private static void parseSingleInput(JsonObject input, WorkflowSpec spec, WorkflowParseResult result) {
        JsonElement dimEl = input.get("dim");
        if (dimEl != null && !dimEl.isJsonNull()) {
            Integer dim = asInt(dimEl);
            if (dim == null) err(result, "input.dim", "必须是整数");
            else spec.input.dim = dim;
        }

        JsonElement xEl = input.get("x");
        if (xEl == null || xEl.isJsonNull()) {
            err(result, "input.x", "缺少坐标 x（必须是整数）");
        } else {
            Integer x = asInt(xEl);
            if (x == null) err(result, "input.x", "必须是整数");
            else spec.input.x = x;
        }

        JsonElement yEl = input.get("y");
        if (yEl == null || yEl.isJsonNull()) {
            err(result, "input.y", "缺少坐标 y（必须是整数）");
        } else {
            Integer y = asInt(yEl);
            if (y == null) err(result, "input.y", "必须是整数");
            else spec.input.y = y;
        }

        JsonElement zEl = input.get("z");
        if (zEl == null || zEl.isJsonNull()) {
            err(result, "input.z", "缺少坐标 z（必须是整数）");
        } else {
            Integer z = asInt(zEl);
            if (z == null) err(result, "input.z", "必须是整数");
            else spec.input.z = z;
        }
    }

    // ====================================================================== nodes

    /** 解析 nodes 数组：节点 id / type / 字段 / 参数 校验，并登记连通性检查需要的信息。 */
    private static void parseNodes(JsonObject json, Ctx ctx) {
        JsonElement nodesEl = json.get("nodes");
        if (nodesEl == null || nodesEl.isJsonNull()) {
            err(ctx.result, "nodes", "缺少 nodes 数组");
        } else if (!nodesEl.isJsonArray()) {
            err(ctx.result, "nodes", "必须是数组");
        } else {
            JsonArray arr = nodesEl.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                parseNode(arr.get(i), i, ctx);
            }
        }
        if (ctx.conditionCount == 0) err(ctx.result, "nodes", "至少需要 1 个 condition 节点");
        if (ctx.taskCount == 0) err(ctx.result, "nodes", "至少需要 1 个 task 节点");
    }

    private static void parseNode(JsonElement nodeEl, int index, Ctx ctx) {
        String base = "nodes[" + index + "]";
        if (nodeEl == null || !nodeEl.isJsonObject()) {
            err(ctx.result, base, "必须是对象");
            return;
        }
        JsonObject node = nodeEl.getAsJsonObject();

        // ---- id：非空字符串，全局唯一 ----
        String id = "";
        boolean idOk = false;
        JsonElement idEl = node.get("id");
        if (idEl == null || idEl.isJsonNull()) {
            err(ctx.result, base + ".id", "不能为空");
        } else if (!isString(idEl)) {
            err(ctx.result, base + ".id", "必须是字符串");
        } else {
            id = idEl.getAsString();
            if (id.trim().isEmpty()) err(ctx.result, base + ".id", "不能为空");
            else idOk = true;
        }
        boolean duplicate = false;
        if (idOk && !ctx.seenNodeIds.add(id)) {
            duplicate = true;
            err(ctx.result, base + ".id", "节点 id \"" + id + "\" 重复");
        }

        // ---- type：condition 或 task ----
        String type = null;
        JsonElement typeEl = node.get("type");
        if (typeEl == null || typeEl.isJsonNull()) {
            err(ctx.result, base + ".type", "缺少节点类型（condition 或 task）");
        } else if (!isString(typeEl)) {
            err(ctx.result, base + ".type", "必须是字符串 condition 或 task");
        } else {
            String t = typeEl.getAsString();
            if ("condition".equals(t) || "task".equals(t)) type = t;
            else err(ctx.result, base + ".type", "必须是 condition 或 task（实际 \"" + t + "\"）");
        }

        if ("condition".equals(type)) {
            ctx.conditionCount++;
            parseConditionNode(node, base, id, ctx);
        } else if ("task".equals(type)) {
            ctx.taskCount++;
            parseTaskNode(node, base, id, ctx);
        }

        // 登记唯一 id（type 可能为 null = 类型无效）：供 edges 存在性 / 方向、order、连通性检查使用。
        // 重复 id 只认第一次出现的那一项，避免重复报错。
        if (idOk && !duplicate) {
            NodeRef ref = new NodeRef(id, type, index);
            ctx.nodesById.put(id, ref);
            if ("task".equals(type)) ctx.taskIdsInOrder.add(id);
        }
    }

    /** condition 节点：只允许 id/type/field/op/value；field 在字段注册表、op 在算子注册表、value 是数字。 */
    private static void parseConditionNode(JsonObject node, String base, String id, Ctx ctx) {
        Set<String> allowed = Set.of("id", "type", "field", "op", "value");
        for (String key : keys(node)) {
            if (!allowed.contains(key)) {
                err(ctx.result, base + "." + key, "未知节点字段（condition 只允许 id/type/field/op/value）");
            }
        }

        WorkflowSpec.Cond cond = new WorkflowSpec.Cond();
        cond.id = id;

        // field
        JsonElement fieldEl = node.get("field");
        if (fieldEl == null || fieldEl.isJsonNull()) {
            err(ctx.result, base + ".field", "缺少字段名");
        } else if (!isString(fieldEl)) {
            err(ctx.result, base + ".field", "必须是字符串");
        } else {
            String field = fieldEl.getAsString();
            cond.field = field;
            if (field.trim().isEmpty()) err(ctx.result, base + ".field", "字段名不能为空");
            else if (!WorkflowMeta.isField(field)) err(ctx.result, base + ".field", "未知字段 " + field);
        }

        // op
        JsonElement opEl = node.get("op");
        if (opEl == null || opEl.isJsonNull()) {
            err(ctx.result, base + ".op", "缺少算子");
        } else if (!isString(opEl)) {
            err(ctx.result, base + ".op", "必须是字符串");
        } else {
            String op = opEl.getAsString();
            cond.op = op;
            if (op.trim().isEmpty()) err(ctx.result, base + ".op", "算子不能为空");
            else if (!WorkflowMeta.isOp(op)) err(ctx.result, base + ".op", "未知算子 \"" + op + "\"（支持 == != < <= > >=）");
        }

        // value：必须是数字（数值型，不接受字符串 / 布尔）
        JsonElement valueEl = node.get("value");
        if (valueEl == null || valueEl.isJsonNull()) {
            err(ctx.result, base + ".value", "缺少比较值");
        } else {
            Double v = asNumber(valueEl);
            if (v == null) err(ctx.result, base + ".value", "必须是数字");
            else if (!Double.isFinite(v)) err(ctx.result, base + ".value", "必须是有限数字");
            else cond.value = v;
        }

        ctx.spec.conditions.add(cond);
    }

    /**
     * task 节点：规范形状 {id,type,kind,params:{...}}；params 缺失时兼容设计稿的扁平写法
     * （节点顶层除 id/type/kind 外的键当作 params）。
     */
    private static void parseTaskNode(JsonObject node, String base, String id, Ctx ctx) {
        WorkflowSpec.TaskDef task = new WorkflowSpec.TaskDef();
        task.id = id;

        // ---- kind：必须在任务注册表 ----
        String kind = "";
        WorkflowMeta.TaskDefMeta meta = null;
        JsonElement kindEl = node.get("kind");
        if (kindEl == null || kindEl.isJsonNull()) {
            err(ctx.result, base + ".kind", "缺少任务类型 kind");
        } else if (!isString(kindEl)) {
            err(ctx.result, base + ".kind", "必须是字符串");
        } else {
            kind = kindEl.getAsString();
            task.kind = kind;
            if (kind.trim().isEmpty()) {
                err(ctx.result, base + ".kind", "任务类型不能为空");
            } else {
                meta = WorkflowMeta.task(kind);
                if (meta == null) {
                    err(ctx.result, base + ".kind", "未知任务类型 \"" + kind
                            + "\"（支持 FILL_WATER / CLEAR_ASH / REFUEL）");
                }
            }
        }

        // ---- params ----
        JsonObject params;
        if (isAbsent(node, "params")) {
            // 兼容扁平写法：把节点顶层除 id/type/kind 外的键收集成 params。
            // （规范输出永远是 params 对象；默认图 / 编辑器保存都走 params。）
            params = new JsonObject();
            for (String key : keys(node)) {
                if ("id".equals(key) || "type".equals(key) || "kind".equals(key)) continue;
                params.add(key, WorkflowSpec.copyJson(node.get(key)));
            }
        } else {
            // 规范形状：params 存在 → 必须是对象；其它多余顶层键报未知节点字段。
            for (String key : keys(node)) {
                if (!"id".equals(key) && !"type".equals(key) && !"kind".equals(key) && !"params".equals(key)) {
                    err(ctx.result, base + "." + key, "未知节点字段（task 只允许 id/type/kind/params；参数请放在 params 对象里）");
                }
            }
            JsonElement paramsEl = node.get("params");
            if (!paramsEl.isJsonObject()) {
                err(ctx.result, base + ".params", "必须是对象");
                ctx.spec.tasks.add(task);
                return;
            }
            params = WorkflowSpec.copyJson(paramsEl.getAsJsonObject()).getAsJsonObject();
        }
        task.params = params;
        if (meta != null) validateTaskParams(kind, params, base + ".params", ctx.result);

        ctx.spec.tasks.add(task);
    }

    /**
     * 校验已知 kind 的参数并补全可选参数默认值（只改 params 这份深拷贝）。
     * 未知参数 key、缺必填参数、类型 / 取值范围错误都带 path 报错。
     */
    private static void validateTaskParams(String kind, JsonObject params, String base, WorkflowParseResult result) {
        WorkflowMeta.TaskDefMeta meta = WorkflowMeta.task(kind);
        if (meta == null) return;

        // 未知参数 key（对照任务注册表的参数列表）
        Set<String> allowedKeys = new HashSet<>();
        for (WorkflowMeta.Param p : meta.params) allowedKeys.add(p.key);
        for (String key : keys(params)) {
            if (!allowedKeys.contains(key)) {
                err(result, base + "." + key, "未知参数（" + kind + " 不支持该参数）");
            }
        }

        switch (kind) {
            case "FILL_WATER" -> {
                // container：string，非空，必填
                requireNonEmptyString(params, "container", base, result);
                // toMb：int > 0，必填
                requirePositiveInt(params, "toMb", base, result);
            }
            case "CLEAR_ASH" -> {
                // slot：int，0..3，可省略（默认 3）
                if (isAbsent(params, "slot")) {
                    params.addProperty("slot", 3);
                } else {
                    Integer slot = asInt(params.get("slot"));
                    if (slot == null) err(result, base + ".slot", "必须是 0..3 的整数");
                    else if (slot < 0 || slot > 3) err(result, base + ".slot", "必须在 0..3 之间（实际 " + slot + "）");
                }
            }
            case "REFUEL" -> {
                // item：string，非空，必填
                requireNonEmptyString(params, "item", base, result);
                // meta：int >= 0，可省略（默认 0）
                if (isAbsent(params, "meta")) {
                    params.addProperty("meta", 0);
                } else {
                    Integer itemMeta = asInt(params.get("meta"));
                    if (itemMeta == null) err(result, base + ".meta", "必须是 >= 0 的整数");
                    else if (itemMeta < 0) err(result, base + ".meta", "必须 >= 0（实际 " + itemMeta + "）");
                }
                // fillTo：int > 0，必填
                requirePositiveInt(params, "fillTo", base, result);
            }
            default -> {
                // 不会到这里（meta 已确认 kind 合法）
            }
        }
    }

    /** 必填非空字符串参数。 */
    private static void requireNonEmptyString(JsonObject params, String key, String base, WorkflowParseResult result) {
        if (isAbsent(params, key)) {
            err(result, base + "." + key, "缺少必填参数");
            return;
        }
        JsonElement el = params.get(key);
        if (!isString(el)) {
            err(result, base + "." + key, "必须是字符串");
            return;
        }
        if (el.getAsString().trim().isEmpty()) {
            err(result, base + "." + key, "不能为空字符串");
        }
    }

    /** 必填的 int > 0 参数（接受 8000.0 这类数学上是整数的 JSON 数字，拒绝字符串 / 小数 / 越界）。 */
    private static void requirePositiveInt(JsonObject params, String key, String base, WorkflowParseResult result) {
        if (isAbsent(params, key)) {
            err(result, base + "." + key, "缺少必填参数");
            return;
        }
        Integer v = asInt(params.get(key));
        if (v == null) {
            err(result, base + "." + key, "必须是大于 0 的整数");
            return;
        }
        if (v <= 0) err(result, base + "." + key, "必须是大于 0 的整数（实际 " + v + "）");
    }

    // ====================================================================== edges

    /**
     * edges：from/to 必须存在、只允许 condition → task、不能自环、不能重复。
     * 返回后做连通性检查：每个 condition 至少一条出边、每个 task 至少一条入边。
     */
    private static void parseEdges(JsonObject json, Ctx ctx) {
        JsonElement edgesEl = json.get("edges");
        if (edgesEl == null || edgesEl.isJsonNull()) {
            err(ctx.result, "edges", "缺少 edges 数组");
        } else if (!edgesEl.isJsonArray()) {
            err(ctx.result, "edges", "必须是数组");
        } else {
            JsonArray arr = edgesEl.getAsJsonArray();
            Set<String> seenPairs = new HashSet<>();
            for (int i = 0; i < arr.size(); i++) {
                parseEdge(arr.get(i), i, ctx, seenPairs);
            }
        }

        // 连通性：只统计合法的 condition → task 边（重复边也计入度数；度数只判是否 > 0）。
        for (NodeRef ref : ctx.nodesById.values()) {
            if ("condition".equals(ref.type) && ctx.outDegree.getOrDefault(ref.id, 0) == 0) {
                err(ctx.result, "nodes[" + ref.index + "]",
                        "条件没有任务：condition \"" + ref.id + "\" 没有出边（至少连一个 task）");
            } else if ("task".equals(ref.type) && ctx.inDegree.getOrDefault(ref.id, 0) == 0) {
                err(ctx.result, "nodes[" + ref.index + "]",
                        "任务没有条件：task \"" + ref.id + "\" 没有入边（至少接一个 condition）");
            }
        }
    }

    private static void parseEdge(JsonElement edgeEl, int index, Ctx ctx, Set<String> seenPairs) {
        String base = "edges[" + index + "]";
        if (edgeEl == null || !edgeEl.isJsonObject()) {
            err(ctx.result, base, "必须是对象");
            return;
        }
        JsonObject edge = edgeEl.getAsJsonObject();
        for (String key : keys(edge)) {
            if (!"from".equals(key) && !"to".equals(key)) {
                err(ctx.result, base + "." + key, "未知边字段（只允许 from/to）");
            }
        }

        String from = readEdgeEnd(edge, "from", base, ctx.result);
        String to = readEdgeEnd(edge, "to", base, ctx.result);

        // 尽量保留部分模型（无效边也放进去，方便回显；raw 里也有原文）。
        WorkflowSpec.Edge e = new WorkflowSpec.Edge();
        if (from != null) e.from = from;
        if (to != null) e.to = to;
        ctx.spec.edges.add(e);

        if (from == null || to == null) return; // 缺端点 / 类型错已报，无法继续校验

        NodeRef fromRef = ctx.nodesById.get(from);
        NodeRef toRef = ctx.nodesById.get(to);
        if (fromRef == null) err(ctx.result, base + ".from", "引用了不存在的节点 \"" + from + "\"");
        if (toRef == null) err(ctx.result, base + ".to", "引用了不存在的节点 \"" + to + "\"");

        // 自环：单独报，不再叠加方向 / 重复的噪音
        if (from.equals(to)) {
            err(ctx.result, base, "不允许自环（from == to == \"" + from + "\"）");
            return;
        }

        if (fromRef == null || toRef == null) return; // 端点不存在：不参与方向 / 度数 / 重复判断

        // 重复边（同一对 from → to 出现多次，报在后出现的边上）
        String pair = from + "\u0000" + to;
        if (!seenPairs.add(pair)) {
            err(ctx.result, base, "重复边 \"" + from + "\" → \"" + to + "\"");
        }

        // 方向：只允许 condition → task
        boolean allowedDirection = "condition".equals(fromRef.type) && "task".equals(toRef.type);
        if (!allowedDirection) {
            err(ctx.result, base, "只允许 condition → task 的边（" + describeNode(fromRef)
                    + " → " + describeNode(toRef) + "）");
            return;
        }

        // 合法边：累计出入度，用于「条件没有任务 / 任务没有条件」检查
        ctx.outDegree.merge(from, 1, Integer::sum);
        ctx.inDegree.merge(to, 1, Integer::sum);
    }

    /** 读取边的 from / to：缺失 / 非字符串 / 空串都报错并返回 null。 */
    private static String readEdgeEnd(JsonObject edge, String key, String base, WorkflowParseResult result) {
        JsonElement el = edge.get(key);
        if (el == null || el.isJsonNull()) {
            err(result, base + "." + key, "缺少 " + key);
            return null;
        }
        if (!isString(el)) {
            err(result, base + "." + key, "必须是字符串");
            return null;
        }
        String s = el.getAsString();
        if (s.trim().isEmpty()) {
            err(result, base + "." + key, "不能为空字符串");
            return null;
        }
        return s;
    }

    private static String describeNode(NodeRef ref) {
        if (ref == null) return "不存在的节点";
        if ("condition".equals(ref.type)) return "condition \"" + ref.id + "\"";
        if ("task".equals(ref.type)) return "task \"" + ref.id + "\"";
        return "未知类型节点 \"" + ref.id + "\"";
    }

    // ====================================================================== order

    /**
     * order：可省略（缺省 = nodes 里 task 的出现顺序）；给定时必须是 task id 列表，
     * 不能有未知 id、不能重复、必须覆盖全部 task（不能遗漏）。
     */
    private static void parseOrder(JsonObject json, Ctx ctx) {
        List<String> taskIds = new ArrayList<>(ctx.taskIdsInOrder);
        JsonElement orderEl = json.get("order");
        if (orderEl == null || orderEl.isJsonNull()) {
            // 缺省：按 nodes 里 task 的顺序
            ctx.spec.order = taskIds;
            return;
        }
        if (!orderEl.isJsonArray()) {
            err(ctx.result, "order", "必须是任务 id 的字符串数组");
            ctx.spec.order = taskIds;
            return;
        }

        JsonArray arr = orderEl.getAsJsonArray();
        List<String> parsed = new ArrayList<>();
        Set<String> seenInOrder = new HashSet<>();
        for (int i = 0; i < arr.size(); i++) {
            String base = "order[" + i + "]";
            JsonElement el = arr.get(i);
            if (el == null || el.isJsonNull() || !isString(el)) {
                err(ctx.result, base, "必须是任务 id 字符串");
                continue;
            }
            String taskId = el.getAsString();
            if (taskId.trim().isEmpty()) {
                err(ctx.result, base, "任务 id 不能为空");
                continue;
            }
            parsed.add(taskId); // 原样保留，方便回显

            NodeRef ref = ctx.nodesById.get(taskId);
            if (ref == null) {
                if (ctx.seenNodeIds.contains(taskId)) {
                    err(ctx.result, base, "节点 \"" + taskId + "\" 不是有效的 task（节点定义有误或 id 重复）");
                } else {
                    err(ctx.result, base, "未知任务 id \"" + taskId + "\"");
                }
            } else if (!"task".equals(ref.type)) {
                if ("condition".equals(ref.type)) {
                    err(ctx.result, base, "\"" + taskId + "\" 是 condition，不是 task id");
                } else {
                    err(ctx.result, base, "\"" + taskId + "\" 不是 task（节点类型无效）");
                }
            }

            if (!seenInOrder.add(taskId)) {
                err(ctx.result, base, "重复的任务 id \"" + taskId + "\"");
            }
        }

        // 必须覆盖全部 task（缺的报错，不自动补）
        for (String taskId : taskIds) {
            if (!seenInOrder.contains(taskId)) {
                err(ctx.result, "order", "遗漏任务 \"" + taskId + "\"（order 必须覆盖全部 task）");
            }
        }
        ctx.spec.order = parsed;
    }

    // ====================================================================== 小工具

    /** 错误统一格式："path: message"。 */
    private static void err(WorkflowParseResult result, String path, String message) {
        result.errors.add(path + ": " + message);
    }

    /** 是否是 JSON 字符串（不是数字 / 布尔 / null）。 */
    private static boolean isString(JsonElement el) {
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString();
    }

    /** 是否是 JSON null 或不存在。 */
    private static boolean isAbsent(JsonObject obj, String key) {
        return !obj.has(key) || obj.get(key).isJsonNull();
    }

    /**
     * 读 JSON 数字（任一数值类型，不要求整数）；不是数字时返回 null。
     * 注意：字符串 "4000"、布尔值不算数字。
     */
    private static Double asNumber(JsonElement el) {
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return null;
        try {
            return el.getAsDouble();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 读严格整数：JSON 数字且数学上是整数、落在 int 范围内（8000 / 8000.0 都接受；8000.5、"8000"、true 拒绝）。
     * 不是整数时返回 null。
     */
    private static Integer asInt(JsonElement el) {
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return null;
        try {
            BigDecimal bd = el.getAsBigDecimal();
            return bd.intValueExact();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 错误消息里展示数字：整数不带 .0。 */
    private static String numberText(double v) {
        if (Double.isFinite(v) && v == Math.rint(v) && Math.abs(v) <= 9_007_199_254_740_992d) {
            return Long.toString((long) v);
        }
        return Double.toString(v);
    }

    /** 把异常消息压成一行（Gson 的错误消息可能带换行）。 */
    private static String oneLine(String message) {
        if (message == null) return "";
        return message.replace('\r', ' ').replace('\n', ' ').trim();
    }

    // ====================================================================== 内部数据结构

    /** 节点登记：id / type（未知类型为 null）/ 在 nodes 数组里的下标（用于把连通性错误指回节点）。 */
    private static final class NodeRef {
        final String id;
        final String type;
        final int index;

        NodeRef(String id, String type, int index) {
            this.id = id;
            this.type = type;
            this.index = index;
        }
    }

    /** 一次解析的上下文：登记节点、task 顺序、出入度，供 edges / order 校验复用。 */
    private static final class Ctx {
        final WorkflowSpec spec;
        final WorkflowParseResult result;
        /** 非空唯一 id → 节点（首次出现；type 可能为 null = 节点类型无效）。 */
        final Map<String, NodeRef> nodesById = new LinkedHashMap<>();
        /** 所有出现过的非空节点 id（含重复 / 类型无效），用于 order 错误措辞。 */
        final Set<String> seenNodeIds = new HashSet<>();
        /** 首次出现的 task id，按 nodes 顺序；order 缺省时用它。 */
        final Set<String> taskIdsInOrder = new LinkedHashSet<>();
        /** 合法 condition → task 边的出度 / 入度（按节点 id）。 */
        final Map<String, Integer> outDegree = new HashMap<>();
        final Map<String, Integer> inDegree = new HashMap<>();
        int conditionCount;
        int taskCount;

        Ctx(WorkflowSpec spec, WorkflowParseResult result) {
            this.spec = spec;
            this.result = result;
        }
    }

    /** Gson 2.2.4 没有 JsonObject.keySet()：把 key 摊平成列表（遍历 entrySet）。 */
    private static java.util.List<String> keys(JsonObject o) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (o != null) for (java.util.Map.Entry<String, JsonElement> e : o.entrySet()) out.add(e.getKey());
        return out;
    }
}
