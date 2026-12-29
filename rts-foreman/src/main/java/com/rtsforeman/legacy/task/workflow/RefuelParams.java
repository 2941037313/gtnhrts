package com.rtsforeman.legacy.task.workflow;

import com.google.gson.JsonObject;

/**
 * 「refuel」工作流模板的参数（来自 {@link WorkflowDefinitionRecord#params}）。
 *
 * <p>这里没有任何“煤炭 / 16 / 64 / 20 tick”的业务常量——这些值全部由工单配置的 JSON 给出。
 * 字段缺失或类型不对时 {@link #fromJson(JsonObject)} 返回 null，定义视为无效。</p>
 */
public final class RefuelParams {
    public static final String TEMPLATE = "refuel";
    public String targetKind;
    public String itemId;
    public int itemMeta;
    public int triggerGap;
    public int fillTo;
    public int intervalTicks;
    /** 目标水位低于这个 mB 数时不触发（0 = 不做水位守卫）。 */
    public int minWaterMb;
    /** 例如 inventory_then_storage：背包不够时允许从可读仓储取料。 */
    public String sourcePolicy;

    public static RefuelParams fromJson(JsonObject p) {
        if (p == null) return null;
        try {
            RefuelParams r = new RefuelParams();
            r.targetKind = reqString(p, "targetKind");
            r.itemId = reqString(p, "itemId");
            r.itemMeta = reqInt(p, "itemMeta");
            r.triggerGap = reqInt(p, "triggerGap");
            r.fillTo = reqInt(p, "fillTo");
            r.intervalTicks = reqInt(p, "intervalTicks");
            r.minWaterMb = reqInt(p, "minWaterMb");
            r.sourcePolicy = reqString(p, "sourcePolicy");
            if (r.targetKind.isEmpty() || r.itemId.isEmpty() || r.sourcePolicy.isEmpty()) return null;
            if (r.itemMeta < 0 || r.triggerGap < 0 || r.fillTo <= 0 || r.intervalTicks <= 0) return null;
            return r;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String reqString(JsonObject p, String name) {
        if (!p.has(name) || !p.get(name).isJsonPrimitive() || !p.getAsJsonPrimitive(name).isString()) {
            throw new IllegalArgumentException(name);
        }
        return p.get(name).getAsString();
    }

    private static int reqInt(JsonObject p, String name) {
        if (!p.has(name) || !p.get(name).isJsonPrimitive() || !p.getAsJsonPrimitive(name).isNumber()) {
            throw new IllegalArgumentException(name);
        }
        return p.get(name).getAsInt();
    }
}
