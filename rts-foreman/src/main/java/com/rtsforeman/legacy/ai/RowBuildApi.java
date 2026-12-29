package com.rtsforeman.legacy.ai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;

/**
 * 给 craftorder 等内部包用的「按布局策略下建设订单」入口：
 * 等价于页面对有 rowPolicyId 的设备点「建设」走的那条路（{@code autobuild_row_build}）——
 * 按设备族的排式布局策略算工作排（槽位复用 / 供能设备 / 线缆 / 多层…），而不是 BatchSitePlanner 的 AUTO 散点。
 *
 * <p>AutoBuildTools 本身是包内可见类，craftorder 包调不到它；这个 public 壳只做转发。</p>
 */
public final class RowBuildApi {
    private RowBuildApi() {}

    /**
     * 按布局策略给 {@code deviceId} 下 1 台设备的建设订单（areaIndex 来自工作区列表下标）。
     * 返回 rowBuild 的 JSON：{ok, orderId, rows, reusedSlots, newSlots, ...} 或 {ok:false, error}。
     */
    public static JsonObject rowBuildFor(int areaIndex, String deviceId, int count) {
        JsonObject a = new JsonObject();
        a.addProperty("areaIndex", areaIndex);
        a.addProperty("deviceId", deviceId == null ? "" : deviceId);
        a.addProperty("count", Math.max(1, count));
        String out = null;
        try {
            out = AutoBuildTools.rowBuild(Minecraft.getMinecraft(), a);
            JsonObject o = new JsonParser().parse(out).getAsJsonObject();
            return o == null ? new JsonObject() : o;
        } catch (Throwable t) {
            JsonObject e = new JsonObject();
            e.addProperty("ok", false);
            e.addProperty("error", "rowBuild 调用失败: " + t);
            return e;
        }
    }
}
