package com.gtnhrts.craftorder;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.api.ui.SimulationUiApi;
import com.gtnhrts.building.construction.BuildOrderManager;
import com.gtnhrts.building.construction.BuildOrderStore;
import com.gtnhrts.external.RtsCraftTreeAdapter;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.FeasibilitySimulator;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.workflow.WorkflowGate;
import net.minecraft.client.Minecraft;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 合成树工单服务（docs/2026-12-24-craftorder-contract.md §2 / §3）。
 *
 * <p>对 AutoBuildTools（lead 接线）友好的入口：</p>
 * <ul>
 *   <li>{@code autobuild_craftorder_create {entryId?}} → {@link #createFromSnapshotJson(String)}</li>
 *   <li>{@code autobuild_craftorder_status {}} → {@link #statusJson()}</li>
 *   <li>{@code autobuild_craftorder_cancel {id}} → {@link #cancelJson(String)}</li>
 *   <li>（可选）{@code autobuild_craftorder_retry {id}} → {@link #retryJson(String)}</li>
 * </ul>
 *
 * <p>实例方法 {@link #createFromSnapshot(String)} / {@link #create(JsonObject, String, String, int)} /
 * {@link #cancel(String)} / {@link #retry(String)} 返回 {@code JsonObject}：
 * 成功 {@code {ok:true, order:{...}, message}}，失败 {@code {ok:false, error:"..."}}。</p>
 *
 * <p>下单只做两件事：把当前仿真 witness 压成有编号的缓存任务列表并持久化；把工单置为 ACTIVE。
 * 真正的串行执行由同包的 {@link CraftOrderRuntime} 完成（受 {@link WorkflowGate} 门控）。</p>
 */
public final class CraftOrderService {
    private static final CraftOrderService INSTANCE = new CraftOrderService();
    private static final int WITNESS_SERIALIZE_MAX_NODES = 8000;

    private CraftOrderService() {}

    public static CraftOrderService get() {
        return INSTANCE;
    }

    // =====================================================================
    //  静态工具入口（AutoBuildTools 一行调用；返回 JSON 字符串）
    // =====================================================================

    /** autobuild_craftorder_status：{@code {"ok":true,"orders":[...],...}}。 */
    public static String statusJson() {
        try {
            return get().statusObject().toString();
        } catch (Throwable t) {
            JsonObject out = new JsonObject();
            out.addProperty("ok", false);
            out.addProperty("error", "读取合成树工单状态失败: " + CraftOrderUtil.brief(t));
            out.add("orders", new JsonArray());
            return out.toString();
        }
    }

    /** 同 {@link #statusJson()}（契约里的 snapshotJson 名字）。 */
    public static String snapshotJson() {
        return statusJson();
    }

    /** autobuild_craftorder_create {entryId?}：用当前 SimulationUiApi 快照的 witness 建单。 */
    public static String createFromSnapshotJson(String entryId) {
        try {
            return get().createFromSnapshot(entryId).toString();
        } catch (Throwable t) {
            return fail("创建合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** 直接用调用方给的 witness JSON 建单（lead 若已拿到 witness 可直接调）。 */
    public static String createJson(JsonObject witnessJson, String targetItemKey, String targetItemName, int count) {
        try {
            return get().create(witnessJson, targetItemKey, targetItemName, count).toString();
        } catch (Throwable t) {
            return fail("创建合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_cancel {id}。 */
    public static String cancelJson(String id) {
        try {
            return get().cancel(id).toString();
        } catch (Throwable t) {
            return fail("取消合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_retry {id}（可选工具）：把当前任务重置为 PENDING、工单回到 ACTIVE。 */
    public static String retryJson(String id) {
        try {
            return get().retry(id).toString();
        } catch (Throwable t) {
            return fail("重试合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_pause {id}：暂停（ACTIVE → PAUSED）。 */
    public static String pauseJson(String id) {
        try {
            return get().pause(id).toString();
        } catch (Throwable t) {
            return fail("暂停合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_resume {id}：继续（PAUSED → ACTIVE）。 */
    public static String resumeJson(String id) {
        try {
            return get().resume(id).toString();
        } catch (Throwable t) {
            return fail("继续合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    /** autobuild_craftorder_delete {id}：删除工单记录（ACTIVE 需先暂停/取消）。 */
    public static String deleteJson(String id) {
        try {
            return get().delete(id).toString();
        } catch (Throwable t) {
            return fail("删除合成树工单失败: " + CraftOrderUtil.brief(t)).toString();
        }
    }

    // =====================================================================
    //  建单
    // =====================================================================

    /**
     * 用最近一次仿真（{@link SimulationUiApi#getSnapshot()}）的 witness 建单并保存。
     *
     * @param entryId 可选（null/空白 = 用快照自己的 target/count）；给定时校验队列条目的目标/数量与仿真一致。
     * @return {ok:true, order:{...}, message} 或 {ok:false, error}
     */
    public JsonObject createFromSnapshot(String entryId) {
        try {
            SimulationUiApi.Snapshot snap = SimulationUiApi.get().getSnapshot();
            if (snap == null || snap.state != SimulationUiApi.State.READY) {
                return fail("仿真结果尚未就绪（state=" + (snap == null ? "null" : snap.state)
                        + "）；请先运行 autobuild_tree_simulate 并等待 READY。");
            }
            FeasibilitySimulator.SimulationResult result = snap.result;
            if (result == null) return fail("仿真快照没有 result，不能建单。");
            if (result.status != FeasibilitySimulator.Status.FEASIBLE) {
                return fail("仿真结果不是 FEASIBLE（当前 " + result.status + "）："
                        + (result.summary == null ? "" : result.summary));
            }
            if (result.witness == null) {
                return fail("仿真结果没有 witness 树（可能不是 FEASIBLE），不能建单。");
            }

            String entryKey = entryId == null ? "" : entryId.trim();
            ProductionQueue.QueueEntry entry = null;
            if (!entryKey.isEmpty()) {
                entry = ProductionQueue.get().findByEntryId(entryKey);
                if (entry == null) {
                    return fail("找不到队列条目 entryId=" + entryKey + "（可能已被移除）；请重新选择队列条目再仿真。");
                }
            }

            String targetKey = snap.target == null ? "" : snap.target.canonicalKey();
            String targetName = "";
            if (snap.target != null) {
                targetName = snap.target.displayName == null ? "" : snap.target.displayName;
                try {
                    ItemKey localized = RtsCraftTreeAdapter.localizeItem(snap.target);
                    if (localized != null && localized.displayName != null && !localized.displayName.isEmpty()) {
                        targetName = localized.displayName;
                    }
                } catch (Throwable ignored) {
                }
            }
            int count = snap.count;

            if (entry != null) {
                String entryItemKey = entry.target == null ? "" : entry.target.canonicalKey();
                if (targetKey.isEmpty() && !entryItemKey.isEmpty()) {
                    targetKey = entryItemKey;
                    targetName = entry.target.displayName == null ? entryItemKey : entry.target.displayName;
                } else if (!targetKey.isEmpty() && !entryItemKey.isEmpty() && !targetKey.equals(entryItemKey)) {
                    return fail("仿真目标（" + targetKey + "）与队列条目 " + entryKey + "（" + entryItemKey
                            + "）不一致；请先对这条队列条目重新仿真。");
                }
                if (count <= 0) {
                    count = entry.getCount();
                } else if (entry.getCount() != count) {
                    return fail("仿真数量（" + count + "）与队列条目 " + entryKey + " 的数量（" + entry.getCount()
                            + "）不一致；请重新仿真后再建单。");
                }
            }
            if (targetKey.isEmpty()) return fail("没有目标物品（仿真快照为空且未提供有效 entryId）。");
            if (count <= 0) return fail("目标数量非法: " + count);

            JsonObject witnessJson;
            try {
                witnessJson = RtsCraftTreeAdapter.treeNodeJson(result.witness, "0", new int[1],
                        WITNESS_SERIALIZE_MAX_NODES);
            } catch (Throwable t) {
                return fail("序列化 witness 失败: " + CraftOrderUtil.brief(t));
            }
            if (witnessJson == null) return fail("序列化 witness 失败（treeNodeJson 返回 null）。");
            return create(witnessJson, targetKey, targetName, count);
        } catch (Throwable t) {
            return fail("从仿真快照建单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 契约里 createFromSimulation(entryId) 的别名。 */
    public JsonObject createFromSimulation(String entryId) {
        return createFromSnapshot(entryId);
    }

    /**
     * 直接把 witness JSON 展平成编号任务列表并建单。
     *
     * @param witnessJson     witness 根节点（{@code RtsCraftTreeAdapter.treeNodeJson} 输出）
     * @param targetItemKey   目标 canonical key；空则取 witness 根 item.key
     * @param targetItemName  目标展示名；空则取 witness 根 item.displayName
     * @param count           目标数量；<=0 则取 witness 根 required（再不行 1）
     * @return {ok:true, order:{...}, message} 或 {ok:false, error}
     */
    public JsonObject create(JsonObject witnessJson, String targetItemKey, String targetItemName, int count) {
        try {
            if (witnessJson == null) return fail("缺少 witness JSON 对象。");
            List<CraftOrderTask> tasks;
            try {
                tasks = CraftOrderPlanner.flatten(witnessJson, targetItemKey, targetItemName, count);
            } catch (Throwable t) {
                return fail("展平 witness 失败: " + CraftOrderUtil.brief(t));
            }
            if (tasks == null) tasks = new ArrayList<>();
            if (tasks.isEmpty()) {
                return fail("witness 里没有可执行的 CRAFT/PLACE 任务（目标可能已由库存满足，或只剩采集叶）。");
            }

            JsonObject rootItem = CraftOrderUtil.obj(witnessJson, "item");
            String key = targetItemKey == null ? "" : targetItemKey.trim();
            String name = targetItemName == null ? "" : targetItemName.trim();
            if (key.isEmpty() && rootItem != null) key = CraftOrderUtil.str(rootItem, "key", "");
            if (name.isEmpty() && rootItem != null) name = CraftOrderUtil.str(rootItem, "displayName", "");
            if (name.isEmpty()) name = key;
            if (key.isEmpty()) return fail("缺少目标物品 key（witness 根节点也没有 item.key）。");

            int total = count;
            if (total <= 0) total = CraftOrderUtil.integer(witnessJson, "required", 0);
            if (total <= 0) total = 1;

            long now = System.currentTimeMillis();
            CraftOrder order = new CraftOrder();
            order.id = UUID.randomUUID().toString();
            order.title = "合成 " + name + " ×" + total;
            order.targetItemKey = key;
            order.targetName = name;
            order.targetCount = total;
            order.tasks = tasks;
            order.history = new ArrayList<>();
            order.lastError = "";
            order.createdAt = CraftOrder.iso(now);
            order.updatedAt = order.createdAt;
            order.worldKey = currentWorldKey();

            CraftOrderTask first = null;
            for (CraftOrderTask t : tasks) {
                if (t != null && CraftOrderTask.STATE_PENDING.equals(t.state)) {
                    first = t;
                    break;
                }
            }
            if (first == null) {
                order.state = CraftOrder.STATE_DONE;
                order.pointerTaskId = "-1";
            } else {
                order.state = CraftOrder.STATE_ACTIVE;
                order.pointerTaskId = String.valueOf(first.seq);
            }

            CraftOrderStore.get().put(order);

            JsonObject out = ok();
            out.add("order", orderJson(order));
            out.addProperty("message", "已创建合成树工单：" + order.title + "，共 " + tasks.size()
                    + " 个任务" + (first == null ? "" : "（执行从 [" + first.seq + "] 开始）"));
            try {
                GtnhRtsMod.LOG.info("[CraftOrder] created {} ({} x{}) with {} task(s), pointer={}",
                        order.id, key, total, tasks.size(), order.pointerTaskId);
            } catch (Throwable ignored) {
            }
            return out;
        } catch (Throwable t) {
            return fail("创建合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    // =====================================================================
    //  取消 / 重试
    // =====================================================================

    /** 取消工单：停掉当前任务对应的 ProductionQueue entry / BuildOrder，任务置 SKIPPED，工单 CANCELLED。 */
    public JsonObject cancel(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null) return fail("找不到工单: " + oid);
            if (CraftOrder.STATE_DONE.equals(order.state)) return fail("工单已完成，无法取消: " + oid);
            if (CraftOrder.STATE_CANCELLED.equals(order.state)) {
                JsonObject out = ok();
                out.add("order", orderJson(order));
                out.addProperty("message", "工单已是 CANCELLED。");
                return out;
            }

            long now = System.currentTimeMillis();
            CraftOrderTask cur = order.currentTask();
            boolean skippedCurrent = false;
            if (cur != null && (CraftOrderTask.STATE_RUNNING.equals(cur.state)
                    || CraftOrderTask.STATE_PENDING.equals(cur.state)
                    || CraftOrderTask.STATE_BLOCKED.equals(cur.state)
                    || CraftOrderTask.STATE_FAILED.equals(cur.state))) {
                if (CraftOrderTask.STATE_RUNNING.equals(cur.state)) stopUnderlying(cur);
                cur.state = CraftOrderTask.STATE_SKIPPED;
                cur.detail = "工单已取消";
                cur.refId = null;
                cur.stateSinceMs = 0L;
                cur.ghostWaitSinceMs = 0L;
                skippedCurrent = true;
            }
            order.state = CraftOrder.STATE_CANCELLED;
            order.lastError = "已取消";
            order.updatedAt = CraftOrder.iso(now);
            if (cur != null && skippedCurrent) {
                order.addHistory(cur, CraftOrder.STATE_CANCELLED, "工单已取消", now);
            }
            store.put(order);
            JsonObject out = ok();
            out.add("order", orderJson(order));
            out.addProperty("message", "工单已取消" + (cur == null ? "" : "（当前任务 [" + cur.seq + "] 已置 SKIPPED）"));
            return out;
        } catch (Throwable t) {
            return fail("取消合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /**
     * 重试工单：把当前任务（BLOCKED / FAILED / RUNNING / SKIPPED / PENDING）重置为 PENDING，
     * 工单回到 ACTIVE，指针指回这条任务（不重排编号、不改已完成任务）。
     */
    public JsonObject retry(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null) return fail("找不到工单: " + oid);
            if (CraftOrder.STATE_DONE.equals(order.state)) return fail("工单已完成，无需重试: " + oid);

            long now = System.currentTimeMillis();
            CraftOrderTask cur = order.currentTask();
            if (cur == null || CraftOrderTask.STATE_DONE.equals(cur.state)) {
                cur = order.firstUnfinished();
            }
            if (cur == null) return fail("工单里没有可重试的任务: " + oid);

            cur.state = CraftOrderTask.STATE_PENDING;
            cur.detail = "";
            cur.refId = null;
            cur.stateSinceMs = 0L;
            cur.ghostWaitSinceMs = 0L;
            order.state = CraftOrder.STATE_ACTIVE;
            order.lastError = "";
            order.pointerTaskId = String.valueOf(cur.seq);
            order.updatedAt = CraftOrder.iso(now);
            order.addHistory(cur, CraftOrderTask.STATE_PENDING, "重试工单（指针重置到 [" + cur.seq + "]）", now);
            store.put(order);

            JsonObject out = ok();
            out.add("order", orderJson(order));
            out.addProperty("message", "工单已重置为 ACTIVE，将从 [" + cur.seq + "] 重新预检执行。");
            return out;
        } catch (Throwable t) {
            return fail("重试合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 暂停工单：ACTIVE → PAUSED。运行时只推进 ACTIVE，暂停后不会再开始新任务。 */
    public JsonObject pause(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null) return fail("找不到工单: " + oid);
            if (!CraftOrder.STATE_ACTIVE.equals(order.state)) {
                return fail("只有 ACTIVE 的工单能暂停（当前 " + order.state + "）。");
            }
            long now = System.currentTimeMillis();
            order.state = CraftOrder.STATE_PAUSED;
            order.updatedAt = CraftOrder.iso(now);
            store.put(order);
            JsonObject out = ok();
            out.add("order", orderJson(order));
            out.addProperty("message", "工单已暂停（PAUSED）；点「继续」恢复。");
            return out;
        } catch (Throwable t) {
            return fail("暂停合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 继续已暂停的工单：PAUSED → ACTIVE（正在 RUNNING 的任务重置计时，暂停期间不算超时）。 */
    public JsonObject resume(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null) return fail("找不到工单: " + oid);
            if (!CraftOrder.STATE_PAUSED.equals(order.state)) {
                return fail("只有 PAUSED 的工单能继续（当前 " + order.state + "）。");
            }
            long now = System.currentTimeMillis();
            order.state = CraftOrder.STATE_ACTIVE;
            CraftOrderTask cur = order.currentTask();
            if (cur != null && CraftOrderTask.STATE_RUNNING.equals(cur.state)) cur.stateSinceMs = now;
            order.updatedAt = CraftOrder.iso(now);
            store.put(order);
            JsonObject out = ok();
            out.add("order", orderJson(order));
            out.addProperty("message", "工单已继续（ACTIVE）。");
            return out;
        } catch (Throwable t) {
            return fail("继续合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 删除工单记录。ACTIVE 的工单要先暂停或取消；PAUSED 且当前任务在 RUNNING 时顺手停掉底层任务。 */
    public JsonObject delete(String id) {
        try {
            if (id == null || id.trim().isEmpty()) return fail("缺少工单 id。");
            String oid = id.trim();
            CraftOrderStore store = CraftOrderStore.get();
            CraftOrder order = store.get(oid);
            if (order == null) return fail("找不到工单: " + oid);
            if (CraftOrder.STATE_ACTIVE.equals(order.state)) {
                return fail("工单还在执行（ACTIVE），请先「暂停」或「取消」再删除。");
            }
            CraftOrderTask cur = order.currentTask();
            if (cur != null && CraftOrderTask.STATE_RUNNING.equals(cur.state)) {
                stopUnderlying(cur);
                cur.state = CraftOrderTask.STATE_SKIPPED;
                cur.refId = null;
            }
            boolean removed = store.remove(oid);
            JsonObject out = ok();
            out.addProperty("deleted", removed);
            out.addProperty("id", oid);
            out.addProperty("message", removed ? "工单已删除。" : "工单不存在或已被删除。");
            return out;
        } catch (Throwable t) {
            return fail("删除合成树工单失败: " + CraftOrderUtil.brief(t));
        }
    }

    /** 取消当前任务真正在跑的东西：CRAFT → discardProductionEntry；PLACE → cancelOrder。 */
    private void stopUnderlying(CraftOrderTask task) {
        if (task == null) return;
        String ref = task.refId;
        if (ref == null || ref.isEmpty()) return;
        try {
            if (CraftOrderTask.KIND_CRAFT.equals(task.kind)) {
                TaskManager.get().discardProductionEntry(ref);
            } else if (CraftOrderTask.KIND_PLACE.equals(task.kind)) {
                BuildOrderManager.get().cancelOrder(ref);
            }
        } catch (Throwable t) {
            try {
                GtnhRtsMod.LOG.warn("[CraftOrder] could not cancel underlying {} {}: {}",
                        task.kind, ref, CraftOrderUtil.brief(t));
            } catch (Throwable ignored) {
            }
        }
    }

    // =====================================================================
    //  查询 JSON
    // =====================================================================

    /** 当前所有工单的 JSON 数组（按存储顺序）。 */
    public JsonArray snapshot() {
        JsonArray arr = new JsonArray();
        try {
            List<CraftOrder> all = CraftOrderStore.get().list();
            for (CraftOrder order : all) {
                if (order == null) continue;
                try {
                    arr.add(orderJson(order));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            try {
                GtnhRtsMod.LOG.warn("[CraftOrder] snapshot failed: {}", CraftOrderUtil.brief(t));
            } catch (Throwable ignored) {
            }
        }
        return arr;
    }

    /** statusJson 的对象版：{@code {ok:true, orders:[...], count, now, gateAllowed}}。 */
    public JsonObject statusObject() {
        JsonObject out = new JsonObject();
        out.addProperty("ok", true);
        JsonArray arr = snapshot();
        out.add("orders", arr);
        out.addProperty("count", arr.size());
        out.addProperty("now", CraftOrder.iso(System.currentTimeMillis()));
        try {
            out.addProperty("gateAllowed", WorkflowGate.get().allows(System.currentTimeMillis()));
        } catch (Throwable ignored) {
        }
        return out;
    }

    // =====================================================================
    //  JSON builders
    // =====================================================================

    /** 工单 → 契约 JSON（含 pointer(int) + pointerTaskId(string) + total/done 便利字段）。 */
    public static JsonObject orderJson(CraftOrder order) {
        JsonObject o = new JsonObject();
        if (order == null) return o;
        int pointer = order.pointerSeq();
        List<CraftOrderTask> tasks = order.tasks == null ? new ArrayList<>() : order.tasks;
        int done = 0;
        JsonArray taskArr = new JsonArray();
        for (CraftOrderTask t : tasks) {
            if (t == null) continue;
            taskArr.add(taskJson(t));
            if (CraftOrderTask.STATE_DONE.equals(t.state) || CraftOrderTask.STATE_SKIPPED.equals(t.state)) done++;
        }
        JsonArray histArr = new JsonArray();
        if (order.history != null) {
            for (CraftOrderHistory h : order.history) {
                if (h != null) histArr.add(historyJson(h));
            }
        }
        o.addProperty("id", CraftOrderUtil.nz(order.id));
        o.addProperty("title", CraftOrderUtil.nz(order.title));
        o.addProperty("targetItemKey", CraftOrderUtil.nz(order.targetItemKey));
        o.addProperty("targetName", CraftOrderUtil.nz(order.targetName));
        o.addProperty("targetCount", order.targetCount);
        o.addProperty("state", CraftOrderUtil.nz(order.state));
        o.addProperty("pointer", pointer);
        o.addProperty("pointerTaskId", CraftOrderUtil.nz(order.pointerTaskId));
        o.addProperty("total", taskArr.size());
        o.addProperty("done", done);
        o.addProperty("lastError", CraftOrderUtil.nz(order.lastError));
        o.addProperty("createdAt", CraftOrderUtil.nz(order.createdAt));
        o.addProperty("updatedAt", CraftOrderUtil.nz(order.updatedAt));
        o.addProperty("worldKey", CraftOrderUtil.nz(order.worldKey));
        o.add("tasks", taskArr);
        o.add("history", histArr);
        return o;
    }

    public static JsonObject taskJson(CraftOrderTask t) {
        JsonObject o = new JsonObject();
        if (t == null) return o;
        o.addProperty("seq", t.seq);
        o.addProperty("kind", CraftOrderUtil.nz(t.kind));
        o.addProperty("title", CraftOrderUtil.nz(t.title));
        o.addProperty("itemKey", CraftOrderUtil.nz(t.itemKey));
        o.addProperty("itemName", CraftOrderUtil.nz(t.itemName));
        o.addProperty("count", t.count);
        o.addProperty("machineId", CraftOrderUtil.nz(t.machineId));
        o.addProperty("machineName", CraftOrderUtil.nz(t.machineName));
        o.addProperty("minTier", t.minTier);
        o.addProperty("deviceId", CraftOrderUtil.nz(t.deviceId));
        o.addProperty("state", CraftOrderUtil.nz(t.state));
        o.addProperty("detail", CraftOrderUtil.nz(t.detail));
        o.addProperty("repaired", t.repaired);
        o.addProperty("origin", CraftOrderUtil.nz(t.origin));
        o.addProperty("createdAt", CraftOrderUtil.nz(t.createdAt));
        return o;
    }

    public static JsonObject historyJson(CraftOrderHistory h) {
        JsonObject o = new JsonObject();
        if (h == null) return o;
        o.addProperty("seq", h.seq);
        o.addProperty("kind", CraftOrderUtil.nz(h.kind));
        o.addProperty("title", CraftOrderUtil.nz(h.title));
        o.addProperty("state", CraftOrderUtil.nz(h.state));
        o.addProperty("detail", CraftOrderUtil.nz(h.detail));
        o.addProperty("at", CraftOrderUtil.nz(h.at));
        return o;
    }

    // =====================================================================
    //  helpers
    // =====================================================================

    private static JsonObject ok() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        return o;
    }

    private static JsonObject fail(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", message == null || message.isEmpty() ? "error" : message);
        return o;
    }

    private static String currentWorldKey() {
        try {
            Minecraft mc = Minecraft.getMinecraft();
            if (mc != null) {
                String key = BuildOrderStore.currentWorldKey(mc);
                if (key != null && !key.isEmpty()) return key;
            }
        } catch (Throwable ignored) {
        }
        return "unknown";
    }
}
